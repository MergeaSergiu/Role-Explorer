package sailpoint.object;
import java.util.*;
public class Filter {
    public enum MatchMode { ANYWHERE, START, END, EXACT }
    public final String op, property; public final Object value; public final List<Filter> children; public boolean ignoreCase; public MatchMode mode;
    Filter(String op, String p, Object v, List<Filter> c) { this.op = op; this.property = p; this.value = v; this.children = c; }
    public static Filter eq(String p, Object v) { return new Filter("EQ", p, v, null); }
    public static Filter like(String p, Object v, MatchMode m) { Filter f = new Filter("LIKE", p, v, null); f.mode = m; return f; }
    public static Filter ignoreCase(Filter f) { f.ignoreCase = true; return f; }
    public static Filter or(Filter... f) { return new Filter("OR", null, null, Arrays.asList(f)); }
    @Override public String toString() {
        if (children != null) { StringJoiner j = new StringJoiner(" || ", "(", ")"); for (Filter c : children) j.add(c.toString()); return j.toString(); }
        return property + ("LIKE".equals(op) ? ".contains" : " == ") + "\"" + value + "\"";
    }
}
