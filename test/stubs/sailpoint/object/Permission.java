package sailpoint.object;
public class Permission {
    public String target, rights;
    public Permission(String target, String rights) { this.target = target; this.rights = rights; }
    public String getTarget() { return target; }
    public String getRights() { return rights; }
}
