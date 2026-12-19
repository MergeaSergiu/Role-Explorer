package sailpoint.object;
import java.util.*;
public class QueryOptions {
    public final List<Filter> filters = new ArrayList<>(); public String orderBy; public int resultLimit, firstRow; public boolean distinct, scopeResults;
    public QueryOptions() { }
    public QueryOptions(Filter... f) { filters.addAll(Arrays.asList(f)); }
    public QueryOptions addFilter(Filter f) { filters.add(f); return this; }
    public void setOrderBy(String s) { orderBy = s; } public void setResultLimit(int i) { resultLimit = i; }
    public void setFirstRow(int i) { firstRow = i; } public void setDistinct(boolean b) { distinct = b; }
    public void setScopeResults(boolean b) { scopeResults = b; }
}
