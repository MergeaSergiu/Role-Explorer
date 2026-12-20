package sailpoint.object;
import java.util.*;
public class Bundle extends SailPointObject {
    public String displayName, type; public boolean disabled; public IdentitySelector selector; public Identity owner;
    public List<Bundle> requirements = new ArrayList<>(), permits = new ArrayList<>(), inheritance = new ArrayList<>();
    public Map<String, String> descriptions = new HashMap<>();
    public List<Profile> profiles = new ArrayList<>(); public boolean orProfiles;
    public Bundle(String id, String name, String type) { setId(id); setName(name); this.type = type; }
    public String getDisplayName() { return displayName; }
    public String getDisplayableName() { return displayName != null ? displayName : getName(); }
    public String getType() { return type; }
    public boolean isDisabled() { return disabled; }
    public IdentitySelector getSelector() { return selector; }
    public Identity getOwner() { return owner; }
    public List<Bundle> getRequirements() { return requirements; }
    public List<Bundle> getPermits() { return permits; }
    public List<Bundle> getInheritance() { return inheritance; }
    public String getDescription(String l) { return descriptions.get(l); }
    public Map<String, String> getDescriptions() { return descriptions; }
    public List<Profile> getProfiles() { return profiles; }
    public boolean isOrProfiles() { return orProfiles; }
}
