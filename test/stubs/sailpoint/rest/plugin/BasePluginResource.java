package sailpoint.rest.plugin;
import java.util.*;
import sailpoint.api.SailPointContext;
public abstract class BasePluginResource {
    /** Test hooks. */
    public static SailPointContext testContext; public static Map<String, String> testSettings = new HashMap<>();
    public abstract String getPluginName();
    protected SailPointContext getContext() { return testContext; }
    protected String getSettingString(String n) { return testSettings.get(n); }
    protected int getSettingInt(String n) { String v = testSettings.get(n); return v == null ? 0 : Integer.parseInt(v); }
}
