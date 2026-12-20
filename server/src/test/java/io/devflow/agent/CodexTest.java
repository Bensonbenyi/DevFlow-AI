/** 适配器未授权、错误完成标志和有界读取回归，不发网络请求。 */
package io.devflow.agent;

import io.devflow.domain.*;
import java.io.*;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class CodexTest {
    /** 未核验镜像无法启用，目录请求和未知适配器在排队前被拒绝。 */
    @Test void unavailable(){
        var adapter=new CodexAdapter("","");
        assertFalse(adapter.toggle(true));
        assertThrows(Failure.class,()->new Command("1","r","main",null,"d","a","codex",null,"directory").validate());
        assertThrows(Failure.class,()->new Command("1","r","main","a","d","a","other").validate());
        assertEquals("builtin",new Command("1","r","main","a","d","a",null).validate().agent());
    }

    /** 拒绝缺少完成标志、过长、截断或提前报成功的输出。 */
    @Test void incomplete(){
        var adapter=new CodexAdapter("","");
        for(String frame:new String[]{"","EVENT {\"type\":\"turn.started\"}\n","EVENT {\"type\":\"turn.failed\"}\n",
                "EVENT {\"type\":\"turn.completed\"}\n","EVENT {","x".repeat(750001)}){
            assertThrows(Failure.class,()->adapter.exchange(new ByteArrayInputStream(frame.getBytes()),
                OutputStream.nullOutputStream(),"demo"));
        }
    }
}
