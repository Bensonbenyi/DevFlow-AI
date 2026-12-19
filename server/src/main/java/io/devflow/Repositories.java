/** 管理白名单来源、受保护的提交引用及隔离 Git 进程。 */
package io.devflow;

import java.io.*;
import java.nio.*;
import java.nio.file.*;
import java.nio.charset.StandardCharsets;
import java.nio.charset.CharacterCodingException;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.stereotype.Component;
import org.springframework.beans.factory.annotation.Value;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.core.scheduler.Scheduler;

interface RepositorySource {
    /** 将已授权的分支固定为完整提交号。 */
    Mono<String> resolve(Command input);
}

record Repo(String repoId,String source,String branch) {}

@Component
class Repositories implements RepositorySource {
    static final Scheduler IO=Schedulers.newBoundedElastic(4,32,"git-files");
    final Path root;
    final Map<Repo,String> sources=new LinkedHashMap<>();

    /** 加载服务端的本地路径和可选远端地址。 */
    @org.springframework.beans.factory.annotation.Autowired
    Repositories(@Value("${devflow.home:.local}") String home,
                 @Value("${DEVFLOW_REMOTE:}") String remote,
                 @Value("${DEVFLOW_BRANCH:main}") String branch,
                 @Value("${DEVFLOW_LOCAL:}") String local){
        root=Path.of(home).toAbsolutePath().normalize();
        sources.put(new Repo("greeting-demo","LOCAL","main"),local.isBlank()?root.resolve("greeting-demo").toString():Path.of(local).toAbsolutePath().normalize().toString());
        if(!remote.isBlank()){
            Failure.require(remote.matches("(https://|ssh://git@)[a-zA-Z0-9.-]+(:[0-9]+)?/[a-zA-Z0-9_./-]+")
                && branch.matches("[a-zA-Z0-9_][a-zA-Z0-9_./-]*"),"INVALID_REMOTE");
            sources.put(new Repo("cloud","REMOTE",branch),remote);
        }
    }
    /** 为测试夹具使用默认本地目录。 */
    Repositories(String home,String remote,String branch){
        this(home,remote,branch,"");
    }
    /** 仅接受白名单内的仓库和分支组合。 */
    Repo allowed(Command c){
        return sources.keySet().stream().filter(r->r.repoId().equals(c.repoId()) && r.branch().equals(c.branch()))
            .findFirst().orElseThrow(()->new Failure(403,"REPO_DENIED"));
    }
    /** 为每个受信仓库分配独立缓存。 */
    Path cache(String id){return root.resolve("cache").resolve(id);}
    /** 只抓指定分支，限制协议并禁用递归子模块。 */
    void fetch(Path dir,String protocol,String url,String branch)throws Exception{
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
                read(dir,sha,c.file());
                git(dir,"update-ref","refs/keep/"+sha,sha);
                return sha;
            }
        }).subscribeOn(IO).onErrorMap(e->!(e instanceof Failure),e->new Failure(400,"FETCH_FAILED"));
    }
    /** 仅提取指定提交中不超过 32 KiB 的普通 UTF-8 文件。 */
    static String read(Path dir,String sha,String file) throws Exception{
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

    /** 以参数数组调用 Git，隔离环境变量并限制输出和执行时间。 */
    static String git(Path dir,String... args) throws Exception {
        List<String> cmd=new ArrayList<>(List.of("git","--literal-pathspecs","-c","protocol.allow=never",
            "-c","core.autocrlf=false","-c","http.followRedirects=false","-c","http.sslVerify=true","-c","credential.helper="));
        cmd.addAll(List.of(args));
        var pb=new ProcessBuilder(cmd).directory(dir.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env=pb.environment();
        env.keySet().removeIf(k->!Set.of("PATH","SYSTEMROOT","WINDIR","TEMP","TMP","HOME","USERPROFILE","COMSPEC","PATHEXT").contains(k.toUpperCase(Locale.ROOT)));
        env.put("GIT_CONFIG_NOSYSTEM","1");
        env.put("GIT_CONFIG_GLOBAL",File.separatorChar=='\\'?"NUL":"/dev/null");
        env.put("GIT_TERMINAL_PROMPT","0");
        String ask=System.getenv("DEVFLOW_ASKPASS"),key=System.getenv("DEVFLOW_SSH_KEY");
        if(ask!=null&&!ask.isBlank()) env.put("GIT_ASKPASS",ask);
        String ssh="ssh -F none -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=10";
        if(key!=null && !key.isBlank()){
            Failure.require(key.matches("[a-zA-Z0-9_./: \\\\-]+"),"INVALID_KEY_PATH");
            ssh+=" -o IdentitiesOnly=yes -i \""+key.replace('\\','/')+"\"";
        }
        env.put("GIT_SSH_COMMAND",ssh);
        Process proc=pb.start();
        proc.getOutputStream().close();
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            Future<byte[]> output=threads.submit(()->proc.getInputStream().readNBytes(1048577));
            try {
                if(!proc.waitFor(30,TimeUnit.SECONDS) || proc.exitValue()!=0) throw new IOException("git failed");
                byte[] bytes=output.get(2,TimeUnit.SECONDS);
                Failure.require(bytes.length<=1048576,"DIFF_BLOCKED");
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } finally {
                if(proc.isAlive()){
                    proc.descendants().forEach(ProcessHandle::destroyForcibly);
                    proc.destroyForcibly().waitFor();
                }
            }
        }
    }
}
