/** 管理白名单来源、受保护的提交引用及隔离 Git 进程。 */
package io.devflow.git;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;


import java.nio.file.*;
import java.nio.charset.CharacterCodingException;
import java.util.*;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.core.scheduler.Scheduler;

@Component
public class Repositories implements RepositorySource {
    public static final Scheduler IO=Schedulers.newBoundedElastic(4,32,"git-files");
    // 跨异步线程保护 Git 抓取至入队的间隙，防止清理删除刚取得的保护引用。
    public final java.util.concurrent.locks.StampedLock references=new java.util.concurrent.locks.StampedLock();
    public final Path root;
    public final boolean demo;
    public final Map<Repo,String> sources=new LinkedHashMap<>();

    /** 加载服务端的本地路径和可选远端地址。 */
    @org.springframework.beans.factory.annotation.Autowired
    public Repositories(@Value("${devflow.home:.local}") String home,
                 @Value("${DEVFLOW_REMOTE:}") String remote,
                 @Value("${DEVFLOW_BRANCH:main}") String branch,
                 @Value("${DEVFLOW_LOCAL:}") String local,
                 @Value("${DEVFLOW_LOCAL_DIRECTORY:}") Boolean directory){
        // 自定义仓库须由部署者另行授权，不能沿用示例项目的默认权限。
        demo=local.isBlank();
        boolean grant=directory==null?local.isBlank():directory;
        root=Path.of(home).toAbsolutePath().normalize();
        sources.put(new Repo("greeting-demo","LOCAL","main",grant),local.isBlank()?root.resolve("greeting-demo").toString():Path.of(local).toAbsolutePath().normalize().toString());
        if(!remote.isBlank()){
            Failure.require(remote.matches("(https://|ssh://git@)[a-zA-Z0-9.-]+(:[0-9]+)?/[a-zA-Z0-9_./-]+")
                && !Arrays.asList(remote.split("/")).contains("..") && !remote.contains("/./")
                && branch.matches("[a-zA-Z0-9_][a-zA-Z0-9_./-]*"),"INVALID_REMOTE");
            sources.put(new Repo("cloud","REMOTE",branch,false),remote);
        }
    }
    /** 为测试夹具使用默认本地目录。 */
    public Repositories(String home,String remote,String branch){
        this(home,remote,branch,"",null);
    }
    /** 仅接受白名单内的仓库和分支组合。 */
    public Repo allowed(Command c){
        return sources.keySet().stream().filter(r->r.repoId().equals(c.repoId()) && r.branch().equals(c.branch()) && (!c.directory()||r.directory()))
            .findFirst().orElseThrow(()->new Failure(403,"REPO_DENIED"));
    }
    /** 为每个受信仓库分配独立缓存。 */
    public Path cache(String id){return root.resolve("cache").resolve(id);}
    /** 只抓指定分支，限制协议并禁用递归子模块。 */
    public void fetch(Path dir,String protocol,String url,String branch)throws Exception{
        git(dir,"-c","protocol."+protocol+".allow=always","fetch","--no-tags","--depth=1",
            "--no-recurse-submodules","--",url,"+refs/heads/"+branch+":refs/heads/current");
    }
    /** 串行抓取同一来源，在校验目标文件后保留本次提交。 */
    public Mono<String> resolve(Command c){
        Repo repo=allowed(c);
        return Mono.fromCallable(()->{
            synchronized(repo){
                Path dir=Files.createDirectories(cache(repo.repoId()));
                String url=sources.get(repo);
                String protocol=repo.source().equals("LOCAL")?"file":url.startsWith("https:")?"https":"ssh";
                git(dir,"init","--bare","--template=");
                fetch(dir,protocol,url,c.branch());
                String sha=git(dir,"rev-parse","refs/heads/current^{commit}").strip();
                snapshot(dir,sha,c);
                git(dir,"update-ref","refs/keep/"+sha,sha);
                return sha;
            }
        }).subscribeOn(IO).onErrorMap(e->!(e instanceof Failure),e->new Failure(400,"FETCH_FAILED"));
    }
    /** 云端重做先验证当前远端访问权，仍使用原始提交。 */
    public Mono<String> retained(Command c,String sha){
        Repo repo=allowed(c);
        return Mono.fromCallable(()->{
            synchronized(repo){
                Path dir=cache(c.repoId());
                if(repo.source().equals("REMOTE")){
                    String url=sources.get(repo);
                    fetch(dir,url.startsWith("https:")?"https":"ssh",url,c.branch());
                }
                Failure.require(sha.equals(git(dir,"rev-parse","refs/keep/"+sha+"^{commit}").strip()),"BASE_UNAVAILABLE");
                snapshot(dir,sha,c);
                return sha;
            }
        }).subscribeOn(IO).onErrorMap(e->new Failure(409,"BASE_UNAVAILABLE"));
    }
    /** 以固定提交树为准，拒绝子模块、链接和超出小仓库预算的快照。 */
    public static Map<String,String> snapshot(Path dir,String sha,Command c)throws Exception{
        if(!c.directory())return Map.of(c.file(),read(dir,sha,c.file()));
        var files=new LinkedHashMap<String,String>();
        long bytes=0;
        for(String entry:git(dir,"ls-tree","-rzl",sha).split("\0")){
            String[] pair=entry.split("\t",2);
            Failure.require(pair.length==2&&pair[0].matches("100(644|755) blob [a-f0-9]+ +[0-9]+"),"INVALID_FILE");
            String path=pair[1];
            Command.validateEntry(path);
            long size=Long.parseLong(pair[0].substring(pair[0].lastIndexOf(' ')+1));
            bytes+=size;
            Failure.require(files.size()<128&&size<=32768&&bytes<=2097152,"FILE_TOO_LARGE");
            String text=git(dir,"cat-file","blob",sha+":"+path);
            Command.safe(text);
            files.put(path,text);
        }
        return files;
    }

    /** 仅提取指定提交中不超过 32 KiB 的普通 UTF-8 文件。 */
    public static String read(Path dir,String sha,String file) throws Exception{
        String entry=git(dir,"ls-tree","-z",sha,"--",file);
        Failure.require(entry.matches("(?s)100(644|755) blob .*") && entry.endsWith("\t"+file+"\0"),"INVALID_FILE");
        String ref=sha+":"+file;
        Failure.require(Integer.parseInt(git(dir,"cat-file","-s",ref).strip())<=32768,"FILE_TOO_LARGE");
        String text;
        try{ text=git(dir,"cat-file","blob",ref); }
        catch(CharacterCodingException e){throw new Failure("INVALID_FILE");}
        Command.safe(text);
        return text;
    }

    /** 控制面通过统一进程入口执行 Git。 */
    public static String git(Path dir,String... args)throws Exception{return GitProcess.git(dir,args);}
}
