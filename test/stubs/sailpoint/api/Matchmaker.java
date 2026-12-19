package sailpoint.api;
import sailpoint.object.Identity;
import sailpoint.object.IdentitySelector;
import sailpoint.tools.GeneralException;
public class Matchmaker {
    /** Test hook: decides whether an identity matches. */
    public interface Rule { boolean matches(IdentitySelector s, Identity i) throws GeneralException; }
    public static Rule rule = (s, i) -> false;
    public Matchmaker(SailPointContext c) { }
    public boolean isMatch(IdentitySelector s, Identity i) throws GeneralException { return rule.matches(s, i); }
}
