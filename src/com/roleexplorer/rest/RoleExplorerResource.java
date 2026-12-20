package com.roleexplorer.rest;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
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
import sailpoint.object.ManagedAttribute;
import sailpoint.object.Permission;
import sailpoint.object.Profile;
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
 *   GET roles/{id}/entitlements                entitlements (profiles) of the role itself and of
 *                                              every role it contains (inherits / requires /
 *                                              permits), walked down the role model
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
    static final int MAX_ENTITLEMENT_ROWS = 2000;
    static final int MAX_NAME_LOOKUP_GROUPS = 50;
    static final int NAME_LOOKUP_CHUNK = 100;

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
    // Entitlements of the role and of the roles it contains
    // ------------------------------------------------------------------

    /** Shared state of one entitlement walk: budgets, scope cache, collected rows. */
    private static final class EntitlementWalk {
        int nodesLeft = MAX_TREE_NODES;
        int rowsLeft = MAX_ENTITLEMENT_ROWS;
        boolean truncated;
        final Map<String, Boolean> scopeCache = new HashMap<String, Boolean>();
        final List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
    }

    @GET
    @Path("roles/{id}/entitlements")
    public Map<String, Object> getEntitlements(@PathParam("id") String id) throws GeneralException {
        Bundle role = loadRole(id);
        EntitlementWalk walk = new EntitlementWalk();

        Map<String, Object> self = summarize(role);
        self.put("orProfiles", role.isOrProfiles());
        self.put("entitlements", entitlementsOf(role, walk));

        // Every role this role contains, directly and further down the model. Out-of-scope
        // roles are left out exactly like everywhere else.
        Set<String> path = new HashSet<String>();
        path.add(role.getId());
        List<Map<String, Object>> contained = new ArrayList<Map<String, Object>>();
        addContained(contained, role, path, 1, walk);

        addDisplayNames(walk.rows);

        Map<String, Object> out = new LinkedHashMap<String, Object>();
        out.put("role", self);
        out.put("contained", contained);
        out.put("truncated", walk.truncated);
        return out;
    }

    /**
     * Adds the roles a role contains: roles it inherits from (their entitlements are part of it),
     * roles it requires (granted together with it) and roles it permits (can be requested).
     * Stops at MAX_TREE_DEPTH levels and MAX_TREE_NODES roles; loops are marked, not followed.
     */
    private void addContained(List<Map<String, Object>> nodes, Bundle role, Set<String> path, int depth,
                              EntitlementWalk walk) throws GeneralException {
        addContainedNodes(nodes, role.getInheritance(), "inherits", path, depth, walk);
        addContainedNodes(nodes, role.getRequirements(), "requires", path, depth, walk);
        addContainedNodes(nodes, role.getPermits(), "permits", path, depth, walk);
    }

    private void addContainedNodes(List<Map<String, Object>> nodes, List<Bundle> roles, String relation,
                                   Set<String> path, int depth, EntitlementWalk walk) throws GeneralException {
        if (roles == null || roles.isEmpty()) return;
        List<Bundle> sorted = new ArrayList<Bundle>(roles);
        sorted.removeAll(Collections.singleton(null));
        Collections.sort(sorted, new Comparator<Bundle>() {
            public int compare(Bundle a, Bundle b) {
                return String.valueOf(a.getName()).compareToIgnoreCase(String.valueOf(b.getName()));
            }
        });
        for (Bundle child : sorted) {
            if (!inScope(child, walk)) continue;
            if (walk.nodesLeft <= 0) {
                walk.truncated = true;
                return;
            }
            walk.nodesLeft--;
            Map<String, Object> node = summarize(child);
            node.put("relation", relation);
            node.put("orProfiles", child.isOrProfiles());
            List<Map<String, Object>> children = new ArrayList<Map<String, Object>>();
            if (path.contains(child.getId())) {
                node.put("cycle", true);
                node.put("entitlements", new ArrayList<Object>());
            } else {
                node.put("entitlements", entitlementsOf(child, walk));
                if (depth >= MAX_TREE_DEPTH) {
                    if (hasContained(child)) walk.truncated = true;
                } else {
                    path.add(child.getId());
                    addContained(children, child, path, depth + 1, walk);
                    path.remove(child.getId());
                }
            }
            node.put("children", children);
            nodes.add(node);
        }
    }

    private static boolean hasContained(Bundle b) {
        return notEmpty(b.getInheritance()) || notEmpty(b.getRequirements()) || notEmpty(b.getPermits());
    }

    private static boolean notEmpty(Collection<?> c) {
        return c != null && !c.isEmpty();
    }

    private boolean inScope(Bundle role, EntitlementWalk walk) throws GeneralException {
        Boolean known = walk.scopeCache.get(role.getId());
        if (known == null) {
            known = isInScope(role);
            walk.scopeCache.put(role.getId(), known);
        }
        return known;
    }

    /**
     * Flattens a role's entitlement profiles into one row per value:
     * application, attribute, value, plus how the profile matches it.
     */
    private List<Map<String, Object>> entitlementsOf(Bundle role, EntitlementWalk walk) {
        List<Map<String, Object>> rows = new ArrayList<Map<String, Object>>();
        List<Profile> profiles = role.getProfiles();
        if (profiles == null) return rows;
        for (Profile p : profiles) {
            if (p == null) continue;
            String app = p.getApplication() != null ? p.getApplication().getName() : null;
            List<Filter> constraints = p.getConstraints();
            if (constraints != null) {
                for (Filter f : constraints) flatten(f, app, false, false, rows, walk);
            }
            List<Permission> permissions = p.getPermissions();
            if (permissions != null) {
                for (Permission perm : permissions) {
                    if (perm == null) continue;
                    Map<String, Object> row = newRow(rows, walk, "permission", app);
                    if (row == null) return rows;
                    row.put("attribute", perm.getTarget());
                    row.put("value", perm.getRights());
                    row.put("operation", "RIGHTS");
                }
            }
        }
        return rows;
    }

    private void flatten(Filter f, String app, boolean any, boolean negated,
                         List<Map<String, Object>> rows, EntitlementWalk walk) {
        if (f == null) return;
        if (f instanceof Filter.CompositeFilter) {
            Filter.CompositeFilter c = (Filter.CompositeFilter) f;
            String op = String.valueOf(c.getOperation());
            boolean childAny = any || "OR".equals(op);
            boolean childNegated = negated ^ "NOT".equals(op);
            List<Filter> children = c.getChildren();
            if (children != null) {
                for (Filter child : children) flatten(child, app, childAny, childNegated, rows, walk);
            }
            return;
        }
        if (f instanceof Filter.LeafFilter) {
            Filter.LeafFilter leaf = (Filter.LeafFilter) f;
            Object value = leaf.getValue();
            List<Object> values = new ArrayList<Object>();
            if (value instanceof Collection) values.addAll((Collection<?>) value);
            else values.add(value);
            for (Object v : values) {
                Map<String, Object> row = newRow(rows, walk, "entitlement", app);
                if (row == null) return;
                row.put("attribute", leaf.getProperty());
                row.put("value", v != null ? v.toString() : null);
                row.put("operation", String.valueOf(leaf.getOperation()));
                row.put("any", any);
                row.put("negated", negated);
            }
            return;
        }
        // Any other filter kind: show it as written.
        Map<String, Object> row = newRow(rows, walk, "expression", app);
        if (row != null) row.put("value", f.toString());
    }

    private Map<String, Object> newRow(List<Map<String, Object>> rows, EntitlementWalk walk, String kind, String app) {
        if (walk.rowsLeft <= 0) {
            walk.truncated = true;
            return null;
        }
        walk.rowsLeft--;
        Map<String, Object> row = new LinkedHashMap<String, Object>();
        row.put("kind", kind);
        row.put("application", app);
        rows.add(row);
        walk.rows.add(row);
        return row;
    }

    /**
     * Looks up the entitlement catalog display name of each value (AD group DNs are hard to
     * read). Best effort: if anything goes wrong the raw values are still shown.
     */
    private void addDisplayNames(List<Map<String, Object>> rows) {
        Map<String, Map<String, List<Map<String, Object>>>> groups =
                new LinkedHashMap<String, Map<String, List<Map<String, Object>>>>();
        for (Map<String, Object> row : rows) {
            if (!"entitlement".equals(row.get("kind"))) continue;
            Object app = row.get("application"), attr = row.get("attribute"), value = row.get("value");
            if (app == null || attr == null || value == null) continue;
            String key = app + "\u0000" + attr;
            Map<String, List<Map<String, Object>>> byValue = groups.get(key);
            if (byValue == null) {
                if (groups.size() >= MAX_NAME_LOOKUP_GROUPS) continue;
                byValue = new LinkedHashMap<String, List<Map<String, Object>>>();
                groups.put(key, byValue);
            }
            List<Map<String, Object>> same = byValue.get(value.toString());
            if (same == null) byValue.put(value.toString(), same = new ArrayList<Map<String, Object>>());
            same.add(row);
        }
        try {
            for (Map.Entry<String, Map<String, List<Map<String, Object>>>> g : groups.entrySet()) {
                String[] k = g.getKey().split("\u0000", 2);
                List<String> values = new ArrayList<String>(g.getValue().keySet());
                for (int i = 0; i < values.size(); i += NAME_LOOKUP_CHUNK) {
                    List<String> chunk = values.subList(i, Math.min(values.size(), i + NAME_LOOKUP_CHUNK));
                    QueryOptions qo = scoped(new QueryOptions());
                    qo.addFilter(Filter.eq("application.name", k[0]));
                    qo.addFilter(Filter.eq("attribute", k[1]));
                    qo.addFilter(Filter.in("value", chunk));
                    Iterator<Object[]> it = getContext().search(ManagedAttribute.class, qo, "value,displayName");
                    while (it.hasNext()) {
                        Object[] r = it.next();
                        if (r[0] == null || r[1] == null || r[1].toString().equals(r[0].toString())) continue;
                        List<Map<String, Object>> hits = g.getValue().get(r[0].toString());
                        if (hits != null) for (Map<String, Object> row : hits) row.put("displayName", r[1].toString());
                    }
                }
            }
        } catch (Exception e) {
            log.debug("RoleExplorer could not look up entitlement display names", e);
        }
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
