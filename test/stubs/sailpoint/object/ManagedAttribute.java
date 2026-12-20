package sailpoint.object;
public class ManagedAttribute extends SailPointObject {
    public Application application; public String attribute, value, displayName;
    public ManagedAttribute(Application app, String attribute, String value, String displayName) {
        this.application = app; this.attribute = attribute; this.value = value; this.displayName = displayName;
        setId("ma-" + app.getName() + "-" + attribute + "-" + value); setName(value);
    }
    public Application getApplication() { return application; }
    public String getAttribute() { return attribute; }
    public String getValue() { return value; }
    public String getDisplayName() { return displayName; }
}
