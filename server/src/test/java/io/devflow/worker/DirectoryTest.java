/** 验证目录工具的逐文件授权、失败恢复与补丁拒收边界。 */
package io.devflow.worker;
import io.devflow.agent.BuiltinAgentAdapter;
import io.devflow.domain.Action;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;
import io.devflow.git.Repositories;
import io.devflow.model.Session;
import io.devflow.task.PatchStats;

import java.nio.file.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;
import static org.junit.jupiter.api.Assertions.*;

class DirectoryTest {
    /** 生成只含字符串参数的可控候选动作。 */
    private Action action(String tool,String... fields){
        var node=Worker.JSON.createObjectNode();
        for(int i=0;i<fields.length;i+=2)node.put(fields[i],fields[i+1]);
        return new Action(tool,node,null,1);
    }

    /** 只有内置示例项目默认开放目录，自定义路径需要显式授权。 */
    @Test void grant(@TempDir Path dir){
        var request=new Command("x","greeting-demo","main",null,"edit","test",null,null,"directory").validate();
        String home=dir.toString();
        assertTrue(new Repositories(home,"","main").allowed(request).directory());
        assertThrows(Failure.class,()->new Repositories(home,"","main",home,null).allowed(request));
        assertThrows(Failure.class,()->new Repositories(home,"","main","",false).allowed(request));
        assertTrue(new Repositories(home,"","main",home,true).allowed(request).directory());
    }

    /** 非唯一匹配后由模型重读并修正，检查每个动作的实际结果。 */
    @Test void retry(@TempDir Path dir)throws Exception{
        var tools=new FileTools(dir);
        tools.prepare(Map.of("a","aaaa","b","bb"),true);
        var steps=new AtomicInteger();
        Session model=result->Mono.just(switch(steps.incrementAndGet()){
            case 1 -> action("list_files");
            case 2 -> {assertEquals("a\nb",result);yield action("search","query","aaaa");}
            case 3 -> {assertEquals("a:1",result);yield action("read_file","path","a");}
            case 4 -> action("replace_text","path","a","old","aa","new","bad");
            case 5 -> {assertEquals("NO_MATCH",result);yield action("read_file","path","a");}
            case 6 -> {assertEquals("aaaa",result);yield action("replace_text","path","a","old","aaaa","new","fixed");}
            case 7 -> action("create_file","path","test/T.java","content","ok");
            case 8 -> action("finish","summary","done");
            default -> throw new AssertionError();
        });
        new BuiltinAgentAdapter(c->model).round(model,tools::act,call->Mono.empty(),1,"").block();
        assertEquals(8,steps.get());
        assertEquals("fixed",Files.readString(dir.resolve("a")));
        assertEquals(2,PatchStats.parse(tools.collect()).size());
        for(Action denied:List.of(action("replace_text","path","b","old","bb","new","bad"),
            action("create_file","path","b","content","bad"),action("read_file","path","../b"),
            action("create_file","path","/tmp/x","content","bad"),action("create_file","path",".git/config","content","bad")))
            assertEquals("TOOL_DENIED",assertThrows(Failure.class,()->tools.act(denied)).getMessage());
        assertEquals("bb",Files.readString(dir.resolve("b")));
    }

    /** 旧版单文件请求不能通过新增工具、额外字段或第二个文件扩大授权。 */
    @Test void single(@TempDir Path dir)throws Exception{
        var tools=new FileTools(dir);
        tools.prepare("a","one");
        for(Action denied:List.of(action("list_files"),action("read_file","path","b"),
            action("create_file","path","b","content","bad")))
            assertEquals("TOOL_DENIED",assertThrows(Failure.class,()->tools.act(denied)).getMessage());
        Files.writeString(dir.resolve("b"),"bad");
        assertEquals("DIFF_BLOCKED",assertThrows(Failure.class,tools::collect).getMessage());
    }

    /** 修改后的忽略规则不能藏匿敏感内容，二进制和超限补丁必须整份拒收。 */
    @Test void reject(@TempDir Path dir)throws Exception{
        var tools=new FileTools(dir);
        tools.prepare(Map.of(".gitignore","build/\n","a","ok"),true);
        Files.writeString(dir.resolve(".gitignore"),"x\n");
        for(String bad:List.of("token=fixtureFake","bad\0")){
            Files.writeString(dir.resolve("x"),bad);
            assertEquals("DIFF_BLOCKED",assertThrows(Failure.class,tools::collect).getMessage());
        }
        Files.delete(dir.resolve("x"));
        for(int i=0;i<33;i++)Files.writeString(dir.resolve("new"+i),"x".repeat(32768));
        assertEquals("DIFF_BLOCKED",assertThrows(Failure.class,tools::collect).getMessage());
    }
}
