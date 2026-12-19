/** 演示待修复的问候逻辑，固定提交另存于 greeting.bundle。 */
public class Greeting {
    /** 构造问候文本，保留空白用户名问题供 Agent 修改。 */
    public static String hello(String name) {
        return "Hello, " + name + "!";
    }
}
