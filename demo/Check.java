/** 在独立副本手工验证问候逻辑。 */
public class Check {
    /** 分别检查空值、空串、空白和普通姓名。 */
    public static void main(String[] args) {
        assert "Hello, guest!".equals(Greeting.hello(null));
        assert "Hello, guest!".equals(Greeting.hello(""));
        assert "Hello, guest!".equals(Greeting.hello("   "));
        assert "Hello, Alice!".equals(Greeting.hello("Alice"));
        System.out.println("4 checks passed");
    }
}
