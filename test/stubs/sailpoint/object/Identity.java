package sailpoint.object;
import java.util.*;
public class Identity extends SailPointObject {
    public String displayName, email; public Identity manager; public boolean inactive, workgroup;
    public Map<String, Object> attributes = new HashMap<>();
    public List<RoleAssignment> roleAssignments = new ArrayList<>();
    public List<Bundle> assignedRoles = new ArrayList<>(), bundles = new ArrayList<>();
    public Identity(String id, String name) { setId(id); setName(name); }
    public String getDisplayName() { return displayName; }
    public String getDisplayableName() { return displayName != null ? displayName : getName(); }
    public String getEmail() { return email; }
    public Object getAttribute(String n) { return attributes.get(n); }
    public Identity getManager() { return manager; }
    public boolean isInactive() { return inactive; }
    public boolean isWorkgroup() { return workgroup; }
    public List<RoleAssignment> getRoleAssignments() { return roleAssignments; }
    public List<Bundle> getBundles() { return bundles; }
    public List<Bundle> getAssignedRoles() { return assignedRoles; }
}
