package sailpoint.object;
import java.util.*;
public class Profile extends SailPointObject {
    public Application application; public String description;
    public List<Filter> constraints = new ArrayList<>(); public List<Permission> permissions = new ArrayList<>();
    public Profile(Application app, Filter... constraints) { this.application = app; this.constraints.addAll(Arrays.asList(constraints)); }
    public Application getApplication() { return application; }
    public List<Filter> getConstraints() { return constraints; }
    public List<Permission> getPermissions() { return permissions; }
    public String getDescription() { return description; }
}
