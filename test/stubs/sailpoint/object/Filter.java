package sailpoint.object;
import java.util.*;
/** Mirrors IdentityIQ's Filter API shape: LeafFilter / CompositeFilter with operation enums. */
public abstract class Filter {
    public enum MatchMode { ANYWHERE, START, END, EXACT }
    public enum LogicalOperation { EQ, NE, LT, GT, LE, GE, IN, CONTAINS_ALL, LIKE, NOTNULL, ISNULL, ISEMPTY, COLLECTION_CONDITION }
    public enum BooleanOperation { AND, OR, NOT }
    public final String op, property; public final Object value; public final List<Filter> children; public boolean ignoreCase; public MatchMode mode;
    Filter(String op, String p, Object v, List<Filter> c) { this.op = op; this.property = p; this.value = v; this.children = c; }

    public static class LeafFilter extends Filter {
        LeafFilter(String op, String p, Object v) { super(op, p, v, null); }
        public String getProperty() { return property; }
        public Object getValue() { return value; }
        public LogicalOperation getOperation() { return LogicalOperation.valueOf(op); }
    }
    public static class CompositeFilter extends Filter {
        CompositeFilter(String op, List<Filter> c) { super(op, null, null, c); }
        public List<Filter> getChildren() { return children; }
        public BooleanOperation getOperation() { return BooleanOperation.valueOf(op); }
    }

    public static Filter eq(String p, Object v) { return new LeafFilter("EQ", p, v); }
    public static Filter ne(String p, Object v) { return new LeafFilter("NE", p, v); }
    public static Filter in(String p, Collection<?> v) { return new LeafFilter("IN", p, new ArrayList<Object>(v)); }
    public static Filter containsAll(String p, Collection<?> v) { return new LeafFilter("CONTAINS_ALL", p, new ArrayList<Object>(v)); }
    public static Filter like(String p, Object v, MatchMode m) { Filter f = new LeafFilter("LIKE", p, v); f.mode = m; return f; }
    public static Filter ignoreCase(Filter f) { f.ignoreCase = true; return f; }
    public static Filter or(Filter... f) { return new CompositeFilter("OR", Arrays.asList(f)); }
    public static Filter and(Filter... f) { return new CompositeFilter("AND", Arrays.asList(f)); }
    public static Filter not(Filter f) { return new CompositeFilter("NOT", Collections.singletonList(f)); }
    @Override public String toString() {
        if (children != null) { StringJoiner j = new StringJoiner(" " + op + " ", "(", ")"); for (Filter c : children) j.add(c.toString()); return j.toString(); }
        return property + ("LIKE".equals(op) ? ".contains" : " " + op + " ") + "\"" + value + "\"";
    }
}
