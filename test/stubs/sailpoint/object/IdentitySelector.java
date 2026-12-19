package sailpoint.object;
import sailpoint.tools.GeneralException;
public class IdentitySelector {
    public Object matchExpression, filter, script, rule; public GroupDefinition population; public String xml = "<IdentitySelector/>";
    public Object getMatchExpression() { return matchExpression; } public Object getFilter() { return filter; }
    public GroupDefinition getPopulation() { return population; } public Object getScript() { return script; }
    public Object getRule() { return rule; } public String toXml() throws GeneralException { return xml; }
}
