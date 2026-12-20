/** 可公开的业务错误。 */
package io.devflow.domain;

public class Failure extends RuntimeException {
    public final int status;
    /** 指定可返回给客户端的状态码和错误标识。 */
    public Failure(int status,String code){ super(code); this.status=status; }
    /** 将普通输入错误映射到 HTTP 400。 */
    public Failure(String code){ this(400,code); }
    /** 条件不满足时中止当前操作。 */
    public static void require(boolean ok,String code){if(!ok) throw new Failure(code);}
}
