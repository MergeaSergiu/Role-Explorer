package sailpoint.object;
import java.util.Date;
public class RoleAssignment {
    public String roleId, roleName, source, assigner; public Date date, startDate, endDate; public boolean negative;
    public RoleAssignment(Bundle b, String source, String assigner, Date date) {
        this.roleId = b.getId(); this.roleName = b.getName(); this.source = source; this.assigner = assigner; this.date = date;
    }
    public String getRoleId() { return roleId; } public String getRoleName() { return roleName; }
    public String getSource() { return source; } public String getAssigner() { return assigner; }
    public Date getDate() { return date; } public Date getStartDate() { return startDate; } public Date getEndDate() { return endDate; }
    public boolean isNegative() { return negative; }
}
