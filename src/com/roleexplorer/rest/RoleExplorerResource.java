package com.roleexplorer.rest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Semaphore;

import javax.ws.rs.DefaultValue;
import javax.ws.rs.GET;
import javax.ws.rs.Path;
import javax.ws.rs.PathParam;
import javax.ws.rs.Produces;
import javax.ws.rs.QueryParam;
import javax.ws.rs.WebApplicationException;
import javax.ws.rs.core.MediaType;
import javax.ws.rs.core.Response;

import org.apache.commons.logging.Log;
import org.apache.commons.logging.LogFactory;

import sailpoint.api.Matchmaker;
import sailpoint.api.SailPointContext;
import sailpoint.object.Bundle;
import sailpoint.object.Filter;
import sailpoint.object.GroupDefinition;
import sailpoint.object.Identity;
import sailpoint.object.IdentitySelector;
import sailpoint.object.QueryOptions;
import sailpoint.object.RoleAssignment;
import sailpoint.rest.plugin.BasePluginResource;
import sailpoint.rest.plugin.RequiredRight;
import sailpoint.tools.GeneralException;

/**
 * Role Explorer REST API. Read-only: no endpoint changes any data.
 *
 * Base URL: /identityiq/plugin/rest/roleexplorer
 *
 *   GET search?q=&type=&limit=                 find roles by name / display name
 *   GET roles/{id}                             role details, parents, children, ancestor tree
 *   GET roles/{id}/identities?kind=&q=&start=&limit=
 *                                              identities that hold the role
 *                                              (kind = assigned | detected)
 *   GET roles/{id}/candidates?maxScan=&maxMatches=
 *                                              identities that match the role's assignment
 *                                              criteria but do not have it assigned yet
 *
 * Security notes:
 *   - Every call needs the ViewRoleExplorerPlugin right (class-level @RequiredRight).
 *   - Identity and role queries honour the caller's IdentityIQ authorization scopes unless the
 *     "respectScopes" plugin setting is turned off.
 *   - User input only ever reaches the database through IdentityIQ Filter objects (bound
 *     parameters), never through string-built queries.
 *   - Request sizes are capped; callers can lower the scan limits but never raise them above
 *     the plugin settings; only a few criteria scans may run at the same time.
 */
@Path("roleexplorer")
@Produces(MediaType.APPLICATION_JSON)
@RequiredRight("ViewRoleExplorerPlugin")
public class RoleExplorerResource extends BasePluginResource {

    private static final Log log = LogFactory.getLog(RoleExplorerResource.class);

    public static final String PLUGIN_NAME = "RoleExplorer";

    static final int MAX_TREE_DEPTH = 10;
    static final int MAX_TREE_NODES = 500;
    static final int MAX_QUERY_LENGTH = 100;
    static final int MAX_ID_LENGTH = 128;
    static final int DECACHE_EVERY = 100;

    static final int DEFAULT_MAX_SCAN = 20000;
    static final int DEFAULT_MAX_MATCHES = 500;
    static final int DEFAULT_CONCURRENT_SCANS = 2;

    /** Limits how many criteria scans run at once across the whole server. */
    static final Semaphore SCAN_PERMITS = new Semaphore(DEFAULT_CONCURRENT_SCANS);

    @Override
    public String getPluginName() {
        return PLUGIN_NAME;
    }

    // ------------------------------------------------------------------
    // Search
    // ------------------------------------------------------------------

    @GET
    @Path("search")
    public Map<String, Object> search(@QueryParam("q") String q,
                                      @QueryParam("type") String type,
                                      @QueryParam("limit") @DefaultValue("50") int limit)
            throws GeneralException {

        QueryOptions qo = scoped(new QueryOptions());
        String term = cleanQuery(q);
        if (term != null) {
            qo.addFilter(Filter.or(
                    Filter.ignoreCase(Filter.like("name", term, Filter.MatchMode.ANYWHERE)),
                    Filter.ignoreCase(Filter.like("displayName", term, Filter.MatchMode.ANYWHERE))));
        }
        String roleType = cleanQuery(type);
        if (roleType != null) {
            qo.addFilter(Filter.eq("type", roleType));
        }
        qo.setOrderBy("name");
        qo.setResultLimit(clamp(limit, 1, 500));

        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        Iterator<Object[]> it = getContext().search(Bundle.class, qo, "id,name,displayName,type,disabled");
        while (it.hasNext()) {
            Object[] r = it.next();
            Map<String, Object> m = new LinkedHashMap<String, Object>();
            m.put("id", r[0]);
            m.put("name", r[1]);
            m.put("displayName", r[2] != null ? r[2] : r[1]);
            m.put("type", r[3]);
            m.put("disabled", r[4]);
            rows.add(m);
        }

        // Distinct role types, for the type filter drop-down.
        List<String> types = new ArrayList<String>();
        QueryOptions tq = scoped(new QueryOptions());
        tq.setDistinct(true);
        tq.setOrderBy("type");
        Iterator<Object[]> ti = getContext().search(Bundle.class, tq, "type");
        while (ti.hasNext()) {
            Object t = ti.next()[0];
            if (t != null) types.add(t.toString());
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("roles", rows);
        out.put("types", types);
        return out;
    }

    // ------------------------------------------------------------------
    // Role details
    // ------------------------------------------------------------------

    @GET
    @Path("roles/{id}")
    public Map<String, Object> getRole(@PathParam("id") String id) throws GeneralException {
        SailPointContext ctx = getContext();
        Bundle role = loadRole(id);

        Map<String, Object> out = summarize(role);
        out.put("description", describe(role));
        Identity owner = role.getOwner();
        out.put("owner", owner != null ? owner.getDisplayableName() : null);

        // Counts of identities holding the role.
        out.put("assignedCount", ctx.countObjects(Identity.class,
                scoped(new QueryOptions(Filter.eq("assignedRoles.id", role.getId())))));
        out.put("detectedCount", ctx.countObjects(Identity.class,
                scoped(new QueryOptions(Filter.eq("bundles.id", role.getId())))));

        // Assignment criteria.
        IdentitySelector selector = role.getSelector();
        out.put("hasSelector", selector != null);
        if (selector != null) {
            out.put("selectorKind", selectorKind(selector));
            out.put("selectorXml", safeXml(selector));
            // A population is stored as a reference, so send its name and filter along.
            GroupDefinition pop = selector.getPopulation();
            if (pop != null) {
                out.put("populationName", pop.getName());
                try {
                    out.put("populationFilter", pop.getFilter() != null ? pop.getFilter().toString() : null);
                } catch (Exception e) {
                    out.put("populationFilter", null);
                }
            }
        }

        // Direct relationships: roles this role is part of ...
        out.put("requiredBy", summarizeAll(findRoles("requirements.id", role.getId())));
        out.put("permittedBy", summarizeAll(findRoles("permits.id", role.getId())));
        out.put("inheritedBy", summarizeAll(findRoles("inheritance.id", role.getId())));
        // ... and roles this role contains / inherits from.
        out.put("requires", summarizeAll(role.getRequirements()));
        out.put("permits", summarizeAll(role.getPermits()));
        out.put("inheritsFrom", summarizeAll(role.getInheritance()));

        // Full upward tree: every role that (directly or indirectly) includes this one.
        Set<String> path = new HashSet<String>();
        path.add(role.getId());
        int[] budget = { MAX_TREE_NODES };
        out.put("ancestors", ancestors(role.getId(), path, 1, budget));
        out.put("ancestorsTruncated", budget[0] <= 0);

        return out;
    }

    /**
     * Recursively walks up from a role to every role that includes it, through
     * required roles, permitted roles and role inheritance (a role that inherits
     * from this one carries it too). The walk stops at MAX_TREE_DEPTH levels and
     * after MAX_TREE_NODES nodes in total, so a dense role model cannot blow up.
     */
    private List<Map<String, Object>> ancestors(String roleId, Set<String> path, int depth, int[] budget)
            throws GeneralException {
        List<Map<String, Object>> nodes = new ArrayList<Map<String, Object>>();
        if (depth > MAX_TREE_DEPTH || budget[0] <= 0) return nodes;

        addAncestorNodes(nodes, findRoles("requirements.id", roleId), "requires", path, depth, budget);
        addAncestorNodes(nodes, findRoles("permits.id", roleId), "permits", path, depth, budget);
        addAncestorNodes(nodes, findRoles("inheritance.id", roleId), "inherits", path, depth, budget);
        return nodes;
    }

    private void addAncestorNodes(List<Map<String, Object>> nodes, List<Bundle> parents, String relation,
                                  Set<String> path, int depth, int[] budget) throws GeneralException {
        for (Bundle parent : parents) {
            if (budget[0] <= 0) return;
            budget[0]--;
            Map<String, Object> node = summarize(parent);
            node.put("relation", relation);
            if (path.contains(parent.getId())) {
                node.put("cycle", true);
                node.put("children", new ArrayList<Object>());
            } else {
                path.add(parent.getId());
                node.put("children", ancestors(parent.getId(), path, depth + 1, budget));
                path.remove(parent.getId());
            }
            nodes.add(node);
        }
    }

    // ------------------------------------------------------------------
    // Identities holding the role
    // ------------------------------------------------------------------

    @GET
    @Path("roles/{id}/identities")
    public Map<String, Object> getIdentities(@PathParam("id") String id,
                                             @QueryParam("kind") @DefaultValue("assigned") String kind,
                                             @QueryParam("q") String q,
                                             @QueryParam("start") @DefaultValue("0") int start,
                                             @QueryParam("limit") @DefaultValue("25") int limit)
            throws GeneralException {
        SailPointContext ctx = getContext();
        Bundle role = loadRole(id);
        boolean detected = "detected".equalsIgnoreCase(kind);

        QueryOptions qo = scoped(new QueryOptions(
                Filter.eq(detected ? "bundles.id" : "assignedRoles.id", role.getId())));
        String term = cleanQuery(q);
        if (term != null) {
            qo.addFilter(Filter.or(
                    Filter.ignoreCase(Filter.like("name", term, Filter.MatchMode.ANYWHERE)),
                    Filter.ignoreCase(Filter.like("displayName", term, Filter.MatchMode.ANYWHERE))));
        }
        int total = ctx.countObjects(Identity.class, qo);

        int first = clamp(start, 0, Integer.MAX_VALUE - 1);
        qo.setOrderBy("name");
        qo.setFirstRow(first);
        qo.setResultLimit(clamp(limit, 1, 200));

        List<String> ids = new ArrayList<String>();
        Iterator<Object[]> it = ctx.search(Identity.class, qo, "id");
        while (it.hasNext()) ids.add((String) it.next()[0]);

        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        for (String identityId : ids) {
            Identity identity = ctx.getObjectById(Identity.class, identityId);
            if (identity == null) continue;
            Map<String, Object> row = identityRow(identity);
            if (!detected) {
                RoleAssignment ra = findAssignment(identity, role);
                if (ra != null) {
                    row.put("source", ra.getSource());
                    row.put("sourceLabel", sourceLabel(ra.getSource()));
                    row.put("assigner", ra.getAssigner());
                    row.put("assignedOn", ra.getDate());
                    row.put("startDate", ra.getStartDate());
                    row.put("endDate", ra.getEndDate());
                }
            }
            rows.add(row);
            ctx.decache(identity);
        }

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("kind", detected ? "detected" : "assigned");
        out.put("total", total);
        out.put("start", first);
        out.put("identities", rows);
        return out;
    }

    // ------------------------------------------------------------------
    // Assignment criteria: who would match but is not assigned yet
    // ------------------------------------------------------------------

    @GET
    @Path("roles/{id}/candidates")
    public Map<String, Object> getCandidates(@PathParam("id") String id,
                                             @QueryParam("maxScan") Integer maxScanParam,
                                             @QueryParam("maxMatches") Integer maxMatchesParam)
            throws GeneralException {
        Bundle role = loadRole(id);
        IdentitySelector selector = role.getSelector();

        if (selector == null) {
            Map<String, Object> out = new LinkedHashMap<String, Object>();
            out.put("hasSelector", false);
            out.put("candidates", new ArrayList<Object>());
            return out;
        }

        // The plugin settings are the ceiling; a caller may only ask for less.
        int maxScan = effectiveLimit(maxScanParam, settingInt("candidateMaxScan", DEFAULT_MAX_SCAN));
        int maxMatches = effectiveLimit(maxMatchesParam, settingInt("candidateMaxMatches", DEFAULT_MAX_MATCHES));

        if (!SCAN_PERMITS.tryAcquire()) {
            throw error(429, "Too many criteria checks are running right now. Try again in a minute.");
        }
        try {
            log.info("RoleExplorer criteria scan for role '" + forLog(role.getName()) + "' (maxScan=" + maxScan
                    + ", maxMatches=" + maxMatches + ")");
            return scanCandidates(role, selector, maxScan, maxMatches);
        } finally {
            SCAN_PERMITS.release();
        }
    }

    private Map<String, Object> scanCandidates(Bundle role, IdentitySelector selector, int maxScan, int maxMatches)
            throws GeneralException {
        SailPointContext ctx = getContext();
        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("hasSelector", true);

        // Everyone who already has the role assigned is skipped.
        Set<String> assigned = new HashSet<String>();
        Iterator<Object[]> ai = ctx.search(Identity.class,
                scoped(new QueryOptions(Filter.eq("assignedRoles.id", role.getId()))), "id");
        while (ai.hasNext()) assigned.add((String) ai.next()[0]);

        // Population to scan: active, non-workgroup identities. When the criteria is a
        // plain population, push its filter into the query so we scan far fewer people.
        QueryOptions qo = scoped(new QueryOptions());
        qo.addFilter(Filter.eq("inactive", false));
        qo.addFilter(Filter.eq("workgroup", false));
        boolean narrowed = false;
        GroupDefinition population = selector.getPopulation();
        if (population != null && population.getFilter() != null && isPopulationOnly(selector)) {
            qo.addFilter(population.getFilter());
            narrowed = true;
        }
        int populationTotal = ctx.countObjects(Identity.class, qo);
        qo.setOrderBy("name");
        qo.setResultLimit(maxScan);

        List<String> ids = new ArrayList<String>();
        Iterator<Object[]> it = ctx.search(Identity.class, qo, "id");
        while (it.hasNext()) ids.add((String) it.next()[0]);

        Matchmaker matchmaker = new Matchmaker(ctx);
        List<Map<String, Object>> candidates = new ArrayList<Map<String, Object>>();
        int scanned = 0;
        int errors = 0;
        boolean stoppedOnMatches = false;
        long started = System.currentTimeMillis();

        for (String identityId : ids) {
            if (assigned.contains(identityId)) continue;
            if (candidates.size() >= maxMatches) {
                stoppedOnMatches = true;
                break;
            }
            Identity identity = ctx.getObjectById(Identity.class, identityId);
            if (identity == null) continue;
            scanned++;
            try {
                if (matchmaker.isMatch(selector, identity)) {
                    Map<String, Object> row = identityRow(identity);
                    // Is the role already detected (has access) even though it is not assigned?
                    row.put("alreadyDetected", hasDetected(identity, role));
                    candidates.add(row);
                }
            } catch (Exception e) {
                // A broken script/rule in the criteria must not stop the whole scan.
                errors++;
                if (errors == 1) log.warn("RoleExplorer could not evaluate criteria of role '" + forLog(role.getName()) + "'", e);
            }
            if (scanned % DECACHE_EVERY == 0) ctx.decache();
        }
        ctx.decache();

        out.put("selectorKind", selectorKind(selector));
        out.put("candidates", candidates);
        out.put("candidateCount", candidates.size());
        out.put("assignedCount", assigned.size());
        out.put("scanned", scanned);
        out.put("populationSize", populationTotal);
        out.put("narrowedByPopulation", narrowed);
        out.put("truncated", stoppedOnMatches || populationTotal > ids.size());
        out.put("errors", errors);
        out.put("elapsedMs", System.currentTimeMillis() - started);
        out.put("maxScan", maxScan);
        out.put("maxMatches", maxMatches);
        return out;
    }

    // ------------------------------------------------------------------
    // Helpers
    // ------------------------------------------------------------------

    private Bundle loadRole(String id) throws GeneralException {
        if (id == null || id.trim().isEmpty() || id.length() > MAX_ID_LENGTH) {
            throw error(400, "Invalid role id.");
        }
        Bundle role = getContext().getObjectById(Bundle.class, id);
        if (role == null) role = getContext().getObjectByName(Bundle.class, id);
        // Same answer for "does not exist" and "outside your scope", and the input is not echoed back.
        if (role == null || !isInScope(role)) throw error(404, "Role not found.");
        return role;
    }

    /** Checks the role against the caller's scopes with the same query rules as every list. */
    private boolean isInScope(Bundle role) throws GeneralException {
        if (!respectScopes()) return true;
        return getContext().countObjects(Bundle.class,
                scoped(new QueryOptions(Filter.eq("id", role.getId())))) > 0;
    }

    private List<Bundle> findRoles(String property, String roleId) throws GeneralException {
        QueryOptions qo = scoped(new QueryOptions(Filter.eq(property, roleId)));
        qo.setOrderBy("name");
        List<Bundle> roles = getContext().getObjects(Bundle.class, qo);
        return roles != null ? roles : new ArrayList<Bundle>();
    }

    /** Applies the logged-in user's IdentityIQ authorization scopes to a query. */
    QueryOptions scoped(QueryOptions qo) {
        if (respectScopes()) qo.setScopeResults(true);
        return qo;
    }

    boolean respectScopes() {
        try {
            String v = getSettingString("respectScopes");
            return v == null || v.trim().isEmpty() || Boolean.parseBoolean(v.trim());
        } catch (Exception e) {
            return true;
        }
    }

    private Map<String, Object> summarize(Bundle b) {
        Map<String, Object> m = new LinkedHashMap<String, Object>();
        m.put("id", b.getId());
        m.put("name", b.getName());
        m.put("displayName", b.getDisplayableName());
        m.put("type", b.getType());
        m.put("disabled", b.isDisabled());
        m.put("hasSelector", b.getSelector() != null);
        return m;
    }

    private List<Map<String, Object>> summarizeAll(List<Bundle> roles) {
        List<Map<String, Object>> out = new ArrayList<Map<String, Object>>();
        if (roles != null) {
            for (Bundle b : roles) out.add(summarize(b));
        }
        return out;
    }

    private Map<String, Object> identityRow(Identity identity) {
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("id", identity.getId());
        row.put("name", identity.getName());
        row.put("displayName", identity.getDisplayableName());
        row.put("email", identity.getEmail());
        Object dept = identity.getAttribute("department");
        row.put("department", dept != null ? dept.toString() : null);
        Identity manager = identity.getManager();
        row.put("manager", manager != null ? manager.getDisplayableName() : null);
        row.put("inactive", identity.isInactive());
        return row;
    }

    static RoleAssignment findAssignment(Identity identity, Bundle role) {
        List<RoleAssignment> assignments = identity.getRoleAssignments();
        if (assignments == null) return null;
        for (RoleAssignment ra : assignments) {
            if (ra.isNegative()) continue;
            if (role.getId().equals(ra.getRoleId()) || role.getName().equals(ra.getRoleName())) return ra;
        }
        return null;
    }

    static boolean hasDetected(Identity identity, Bundle role) {
        List<Bundle> detected = identity.getBundles();
        if (detected == null) return false;
        for (Bundle b : detected) {
            if (role.getId().equals(b.getId())) return true;
        }
        return false;
    }

    /** Turns IdentityIQ's assignment source codes into words people recognise. */
    static String sourceLabel(String source) {
        if (source == null) return "Unknown";
        if ("Rule".equalsIgnoreCase(source)) return "Automatic (assignment rule / birthright)";
        if ("LCM".equalsIgnoreCase(source)) return "Access request";
        if ("UI".equalsIgnoreCase(source)) return "Manual (identity page)";
        if ("Batch".equalsIgnoreCase(source)) return "Batch request";
        if ("Certification".equalsIgnoreCase(source)) return "Certification";
        if ("Workflow".equalsIgnoreCase(source)) return "Workflow";
        if ("Task".equalsIgnoreCase(source)) return "Task";
        return source;
    }

    static String selectorKind(IdentitySelector s) {
        List<String> parts = new ArrayList<String>();
        if (s.getMatchExpression() != null) parts.add("Attribute match");
        if (s.getFilter() != null) parts.add("Filter");
        if (s.getPopulation() != null) parts.add("Population");
        if (s.getScript() != null) parts.add("Script");
        if (s.getRule() != null) parts.add("Rule");
        if (parts.isEmpty()) return "Empty";
        StringBuilder sb = new StringBuilder();
        for (String p : parts) {
            if (sb.length() > 0) sb.append(" + ");
            sb.append(p);
        }
        return sb.toString();
    }

    static boolean isPopulationOnly(IdentitySelector s) {
        return s.getMatchExpression() == null && s.getFilter() == null
                && s.getScript() == null && s.getRule() == null;
    }

    private static String safeXml(IdentitySelector s) {
        try {
            return s.toXml();
        } catch (Exception e) {
            return null;
        }
    }

    private static String describe(Bundle role) {
        try {
            String d = role.getDescription("en_US");
            if (d == null && role.getDescriptions() != null && !role.getDescriptions().isEmpty()) {
                d = role.getDescriptions().values().iterator().next();
            }
            return d;
        } catch (Exception e) {
            return null;
        }
    }

    /** Trims a search term, treats blank as "no filter" and caps the length. */
    static String cleanQuery(String q) {
        if (q == null) return null;
        String t = q.trim();
        if (t.isEmpty()) return null;
        return t.length() > MAX_QUERY_LENGTH ? t.substring(0, MAX_QUERY_LENGTH) : t;
    }

    /** A caller-supplied limit can lower the configured ceiling but never raise it. */
    static int effectiveLimit(Integer requested, int ceiling) {
        int c = Math.max(1, ceiling);
        if (requested == null || requested < 1) return c;
        return Math.min(requested, c);
    }

    int settingInt(String name, int dflt) {
        try {
            int v = getSettingInt(name);
            return v > 0 ? v : dflt;
        } catch (Exception e) {
            return dflt;
        }
    }

    /** Strips line breaks so a crafted role name cannot forge extra log lines. */
    static String forLog(String s) {
        return s == null ? null : s.replaceAll("[\\r\\n\\t]", "_");
    }

    static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    static WebApplicationException error(int status, String message) {
        Map<String, Object> body = new LinkedHashMap<String, Object>();
        body.put("message", message);
        return new WebApplicationException(
                Response.status(status).type(MediaType.APPLICATION_JSON).entity(body).build());
    }
}
