/** 内部 HTTPS 协议固定版本、身份和代次。动作只携带工具名与参数。 */
package io.devflow.remote;

import io.devflow.domain.Action;
import java.util.*;

public final class Protocol {
    public record Key(long task,int attempt,UUID lease){}
    public record Frame(int v,Key key,String op,long until,int seq,Map<String,String> files,boolean directory,
                        Action action,String patch){}
    public record Reply(int v,Key key,String op,int seq,String value,String error){}
    public static final int LIMIT=16*1024*1024;
}
