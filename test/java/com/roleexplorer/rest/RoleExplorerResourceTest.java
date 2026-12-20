package com.roleexplorer.rest;

import static org.junit.jupiter.api.Assertions.*;

import java.util.*;
import javax.ws.rs.WebApplicationException;

import org.junit.jupiter.api.*;

import sailpoint.api.Matchmaker;
import sailpoint.object.*;
import sailpoint.rest.plugin.BasePluginResource;
import sailpoint.rest.plugin.RequiredRight;

@SuppressWarnings("unchecked")
class RoleExplorerResourceTest {

    FakeContext ctx;
    RoleExplorerResource api;
    Bundle itRead, analyst, senior, controller, birthright;

    @BeforeEach
    void setUp() {
        ctx = new FakeContext();
        BasePluginResource.testContext = ctx;
        BasePluginResource.testSettings = new HashMap<>();
        Matchmaker.rule = (s, i) -> "Finance".equals(i.getAttribute("department"));
        api = new RoleExplorerResource();

        itRead = ctx.role("IT-SAP-Read", "it");
        analyst = ctx.role("Finance Analyst", "business");
        senior = ctx.role("Senior Finance Analyst", "business");
        controller = ctx.role("Controller", "business");
        birthright = ctx.role("Birthright-All", "birthright");

        analyst.requirements.add(itRead);      // analyst requires IT role
        senior.inheritance.add(analyst);       // senior inherits analyst
        controller.permits.add(itRead);        // controller permits IT role
        analyst.selector = new IdentitySelector();
        analyst.selector.matchExpression = "department=Finance";
    }

    @AfterEach
    void releasePermits() {
        // Make sure no test leaves the scan semaphore drained.
        RoleExplorerResource.SCAN_PERMITS.drainPermits();
        RoleExplorerResource.SCAN_PERMITS.release(RoleExplorerResource.DEFAULT_CONCURRENT_SCANS);
    }

    static List<Map<String, Object>> list(Object o) { return (List<Map<String, Object>>) o; }
    static List<Object> names(Object rows) { List<Object> n = new ArrayList<>(); for (Map<String, Object> r : list(rows)) n.add(r.get("name")); return n; }
    static int status(WebApplicationException e) { return e.getResponse().getStatus(); }

    // ---------------------------------------------------------------- authorization

    @Test
    void everyEndpointRequiresThePluginRight() {
        RequiredRight rr = RoleExplorerResource.class.getAnnotation(RequiredRight.class);
        assertNotNull(rr, "class must carry @RequiredRight");
        assertArrayEquals(new String[] { "ViewRoleExplorerPlugin" }, rr.value());
        for (java.lang.reflect.Method m : RoleExplorerResource.class.getDeclaredMethods()) {
            if (m.isAnnotationPresent(javax.ws.rs.GET.class)) {
                assertFalse(m.isAnnotationPresent(sailpoint.rest.plugin.RequiredRight.class) && m.getAnnotation(RequiredRight.class).value().length == 0,
                        m.getName() + " must not relax the right");
            }
            // Read-only API: no write verbs at all.
            assertFalse(m.isAnnotationPresent(javax.ws.rs.POST.class) || m.isAnnotationPresent(javax.ws.rs.PUT.class)
                    || m.isAnnotationPresent(javax.ws.rs.DELETE.class), m.getName() + " must not change data");
        }
    }

    @Test
    void allQueriesAreScopedByDefault() throws Exception {
        api.search("", null, 50);
        api.getRole(itRead.getId());
        api.getIdentities(analyst.getId(), "assigned", null, 0, 25);
        api.getCandidates(analyst.getId(), null, null);
        assertFalse(ctx.queries.isEmpty());
        for (QueryOptions q : ctx.queries) assertTrue(q.scopeResults, "unscoped query: " + q.filters);
    }

    @Test
    void scopingCanBeSwitchedOffInSettings() throws Exception {
        BasePluginResource.testSettings.put("respectScopes", "false");
        api.search("", null, 50);
        for (QueryOptions q : ctx.queries) assertFalse(q.scopeResults);
    }

    @Test
    void outOfScopeRolesAreInvisible() throws Exception {
        ctx.outOfScope.add(controller.getId());
        assertFalse(names(api.search("", null, 50).get("roles")).contains("Controller"));
        WebApplicationException e = assertThrows(WebApplicationException.class, () -> api.getRole(controller.getId()));
        assertEquals(404, status(e), "out-of-scope role must look like a missing one");
        assertFalse(names(api.getRole(itRead.getId()).get("permittedBy")).contains("Controller"));
    }

    @Test
    void outOfScopeIdentitiesAreInvisible() throws Exception {
        Identity a = ctx.identity("alice"); a.assignedRoles.add(analyst);
        Identity b = ctx.identity("bob"); b.assignedRoles.add(analyst);
        ctx.outOfScope.add("bob");
        Map<String, Object> r = api.getIdentities(analyst.getId(), "assigned", null, 0, 25);
        assertEquals(1, r.get("total"));
        assertEquals(Collections.singletonList("alice"), names(r.get("identities")));
        assertEquals(1, api.getRole(analyst.getId()).get("assignedCount"));
    }

    // ---------------------------------------------------------------- input validation

    @Test
    void unknownRoleIs404WithoutEchoingInput() {
        String evil = "<script>alert(1)</script>";
        WebApplicationException e = assertThrows(WebApplicationException.class, () -> api.getRole(evil));
        assertEquals(404, status(e));
        assertFalse(String.valueOf(e.getResponse().getEntity()).contains("script"));
    }

    @Test
    void oversizedOrBlankRoleIdIs400() {
        char[] big = new char[RoleExplorerResource.MAX_ID_LENGTH + 1];
        Arrays.fill(big, 'a');
        assertEquals(400, status(assertThrows(WebApplicationException.class, () -> api.getRole(new String(big)))));
        assertEquals(400, status(assertThrows(WebApplicationException.class, () -> api.getRole("  "))));
        assertEquals(400, status(assertThrows(WebApplicationException.class, () -> api.getRole(null))));
    }

    @Test
    void searchTermIsTrimmedAndCapped() throws Exception {
        assertNull(RoleExplorerResource.cleanQuery("   "));
        assertEquals("abc", RoleExplorerResource.cleanQuery("  abc "));
        char[] big = new char[5000];
        Arrays.fill(big, 'x');
        assertEquals(RoleExplorerResource.MAX_QUERY_LENGTH, RoleExplorerResource.cleanQuery(new String(big)).length());
        // SQL-looking input is just a literal search term passed as a bound filter value.
        Map<String, Object> r = api.search("' OR 1=1 --", null, 50);
        assertTrue(list(r.get("roles")).isEmpty());
    }

    @Test
    void pagingAndLimitsAreClamped() throws Exception {
        for (int i = 0; i < 300; i++) { Identity x = ctx.identity(String.format("u%03d", i)); x.assignedRoles.add(analyst); }
        Map<String, Object> r = api.getIdentities(analyst.getId(), "assigned", null, -50, 100000);
        assertEquals(0, r.get("start"));
        assertEquals(200, list(r.get("identities")).size());
        assertEquals(300, r.get("total"));
        api.search(null, null, 999999);
        assertEquals(500, ctx.queries.get(ctx.queries.size() - 2).resultLimit);
    }

    // ---------------------------------------------------------------- features

    @Test
    void searchFindsRolesByNameCaseInsensitive() throws Exception {
        assertEquals(Arrays.asList("Finance Analyst", "Senior Finance Analyst"), names(api.search("finance", null, 50).get("roles")));
        assertEquals(Collections.singletonList("Birthright-All"), names(api.search("", "birthright", 50).get("roles")));
        assertTrue(((List<String>) api.search("", null, 50).get("types")).containsAll(Arrays.asList("it", "business", "birthright")));
    }

    @Test
    void roleShowsWhatItIsPartOfAndTheFullTree() throws Exception {
        Map<String, Object> r = api.getRole(itRead.getId());
        assertEquals(Collections.singletonList("Finance Analyst"), names(r.get("requiredBy")));
        assertEquals(Collections.singletonList("Controller"), names(r.get("permittedBy")));
        List<Map<String, Object>> tree = list(r.get("ancestors"));
        assertEquals(2, tree.size());
        Map<String, Object> analystNode = tree.get(0);
        assertEquals("requires", analystNode.get("relation"));
        Map<String, Object> seniorNode = list(analystNode.get("children")).get(0);
        assertEquals("Senior Finance Analyst", seniorNode.get("name"));
        assertEquals("inherits", seniorNode.get("relation"));
        assertEquals(false, r.get("ancestorsTruncated"));
    }

    @Test
    void roleShowsWhatItContains() throws Exception {
        Map<String, Object> r = api.getRole(analyst.getId());
        assertEquals(Collections.singletonList("IT-SAP-Read"), names(r.get("requires")));
        assertEquals(Collections.singletonList("Senior Finance Analyst"), names(r.get("inheritedBy")));
        assertEquals(true, r.get("hasSelector"));
        assertEquals("Attribute match", r.get("selectorKind"));
    }

    @Test
    void cyclesInTheRoleModelAreMarkedNotFollowedForever() throws Exception {
        Bundle a = ctx.role("A", "business"), b = ctx.role("B", "business");
        a.requirements.add(b);
        b.requirements.add(a);
        Map<String, Object> r = api.getRole("A");
        Map<String, Object> bNode = list(r.get("ancestors")).get(0);
        Map<String, Object> aAgain = list(bNode.get("children")).get(0);
        assertEquals(true, aAgain.get("cycle"));
        assertTrue(list(aAgain.get("children")).isEmpty());
    }

    @Test
    void denseRoleModelIsCappedSoTheTreeCannotExplode() throws Exception {
        // 6 layers of 6 roles, each requiring every role in the layer below: 6^6 paths without a cap.
        List<Bundle> below = Collections.singletonList(itRead);
        for (int layer = 0; layer < 6; layer++) {
            List<Bundle> current = new ArrayList<>();
            for (int i = 0; i < 6; i++) {
                Bundle x = ctx.role("L" + layer + "-" + i, "business");
                x.requirements.addAll(below);
                current.add(x);
            }
            below = current;
        }
        long t = System.currentTimeMillis();
        Map<String, Object> r = api.getRole(itRead.getId());
        assertEquals(true, r.get("ancestorsTruncated"));
        assertTrue(countNodes(list(r.get("ancestors"))) <= RoleExplorerResource.MAX_TREE_NODES);
        assertTrue(System.currentTimeMillis() - t < 5000);
    }

    static int countNodes(List<Map<String, Object>> nodes) {
        int n = 0;
        for (Map<String, Object> x : nodes) n += 1 + countNodes(list(x.get("children")));
        return n;
    }

    @Test
    void assignedIdentitiesShowHowTheRoleWasAssigned() throws Exception {
        Identity a = ctx.identity("alice");
        a.assignedRoles.add(birthright);
        a.roleAssignments.add(new RoleAssignment(birthright, "Rule", "spadmin", new Date(0)));
        Identity b = ctx.identity("bob");
        b.assignedRoles.add(birthright);
        b.roleAssignments.add(new RoleAssignment(birthright, "LCM", "manager1", new Date(0)));
        List<Map<String, Object>> rows = list(api.getIdentities(birthright.getId(), "assigned", null, 0, 25).get("identities"));
        assertEquals("Automatic (assignment rule / birthright)", rows.get(0).get("sourceLabel"));
        assertEquals("Access request", rows.get(1).get("sourceLabel"));
        assertEquals("manager1", rows.get(1).get("assigner"));
    }

    @Test
    void negativeAssignmentsAreIgnored() {
        Identity a = ctx.identity("alice");
        RoleAssignment neg = new RoleAssignment(birthright, "UI", "x", null);
        neg.negative = true;
        a.roleAssignments.add(neg);
        assertNull(RoleExplorerResource.findAssignment(a, birthright));
    }

    @Test
    void detectedIdentitiesAndSearchWithinARole() throws Exception {
        Identity a = ctx.identity("alice"); a.bundles.add(itRead);
        Identity b = ctx.identity("bob"); b.bundles.add(itRead);
        ctx.identity("carol");
        assertEquals(2, api.getRole(itRead.getId()).get("detectedCount"));
        Map<String, Object> r = api.getIdentities(itRead.getId(), "detected", "BO", 0, 25);
        assertEquals(1, r.get("total"));
        assertEquals(Collections.singletonList("bob"), names(r.get("identities")));
    }

    @Test
    void candidatesAreMatchesThatAreNotAssignedYet() throws Exception {
        Identity a = ctx.identity("alice"); a.attributes.put("department", "Finance"); a.assignedRoles.add(analyst);
        Identity b = ctx.identity("bob"); b.attributes.put("department", "Finance"); b.bundles.add(analyst);
        Identity c = ctx.identity("carol"); c.attributes.put("department", "HR");
        Identity d = ctx.identity("dave"); d.attributes.put("department", "Finance"); d.inactive = true;
        Map<String, Object> r = api.getCandidates(analyst.getId(), null, null);
        List<Map<String, Object>> rows = list(r.get("candidates"));
        assertEquals(Collections.singletonList("bob"), names(rows), "assigned, non-matching and inactive identities are left out");
        assertEquals(true, rows.get(0).get("alreadyDetected"));
        assertEquals(1, r.get("assignedCount"));
    }

    @Test
    void roleWithoutCriteriaReturnsNoCandidates() throws Exception {
        Map<String, Object> r = api.getCandidates(itRead.getId(), null, null);
        assertEquals(false, r.get("hasSelector"));
        assertTrue(list(r.get("candidates")).isEmpty());
    }

    @Test
    void callerCannotRaiseScanLimitsAboveTheSettings() throws Exception {
        BasePluginResource.testSettings.put("candidateMaxScan", "100");
        BasePluginResource.testSettings.put("candidateMaxMatches", "10");
        Map<String, Object> r = api.getCandidates(analyst.getId(), 1000000, 10000);
        assertEquals(100, r.get("maxScan"));
        assertEquals(10, r.get("maxMatches"));
        r = api.getCandidates(analyst.getId(), 5, 2);
        assertEquals(5, r.get("maxScan"));
        assertEquals(2, r.get("maxMatches"));
        assertEquals(RoleExplorerResource.DEFAULT_MAX_SCAN, RoleExplorerResource.effectiveLimit(-1, RoleExplorerResource.DEFAULT_MAX_SCAN));
    }

    @Test
    void scanStopsAtMaxMatches() throws Exception {
        for (int i = 0; i < 50; i++) ctx.identity("f" + i).attributes.put("department", "Finance");
        Map<String, Object> r = api.getCandidates(analyst.getId(), null, 5);
        assertEquals(5, list(r.get("candidates")).size());
        assertEquals(true, r.get("truncated"));
    }

    @Test
    void brokenCriteriaScriptIsCountedNotFatal() throws Exception {
        ctx.identity("alice").attributes.put("department", "Finance");
        ctx.identity("bob");
        Matchmaker.rule = (s, i) -> { if (i.getName().equals("bob")) throw new IllegalStateException("script NPE"); return true; };
        Map<String, Object> r = api.getCandidates(analyst.getId(), null, null);
        assertEquals(1, r.get("errors"));
        assertEquals(Collections.singletonList("alice"), names(r.get("candidates")));
    }

    @Test
    void tooManyConcurrentScansAreRejectedWith429() throws Exception {
        RoleExplorerResource.SCAN_PERMITS.drainPermits();
        WebApplicationException e = assertThrows(WebApplicationException.class, () -> api.getCandidates(analyst.getId(), null, null));
        assertEquals(429, status(e));
    }

    @Test
    void scanPermitIsReleasedEvenWhenTheScanFails() throws Exception {
        int before = RoleExplorerResource.SCAN_PERMITS.availablePermits();
        BasePluginResource.testContext = new FakeContext() {
            { roles.put(analyst.getId(), analyst); }
            @Override public <T extends SailPointObject> Iterator<Object[]> search(Class<T> c, QueryOptions q, String p) {
                throw new RuntimeException("database down");
            }
        };
        assertThrows(RuntimeException.class, () -> api.getCandidates(analyst.getId(), null, null));
        assertEquals(before, RoleExplorerResource.SCAN_PERMITS.availablePermits());
    }

    @Test
    void identitiesAreDecachedToProtectMemory() throws Exception {
        for (int i = 0; i < 250; i++) ctx.identity("p" + i);
        api.getCandidates(analyst.getId(), null, null);
        assertTrue(ctx.decacheCalls >= 2);
    }

    @Test
    void populationOnlyCriteriaIsPushedIntoTheQuery() throws Exception {
        IdentitySelector sel = new IdentitySelector();
        sel.population = new GroupDefinition();
        sel.population.setName("Finance people");
        sel.population.filter = Filter.eq("department", "Finance");
        birthright.selector = sel;
        ctx.identity("alice").attributes.put("department", "Finance");
        ctx.identity("bob").attributes.put("department", "HR");
        Matchmaker.rule = (s, i) -> true;
        Map<String, Object> r = api.getCandidates(birthright.getId(), null, null);
        assertEquals(true, r.get("narrowedByPopulation"));
        assertEquals(1, r.get("scanned"));
        assertEquals("Finance people", api.getRole(birthright.getId()).get("populationName"));
    }

    @Test
    void sourceLabels() {
        assertEquals("Unknown", RoleExplorerResource.sourceLabel(null));
        assertEquals("Manual (identity page)", RoleExplorerResource.sourceLabel("ui"));
        assertEquals("SomethingNew", RoleExplorerResource.sourceLabel("SomethingNew"));
    }

    @Test
    void roleNamesCannotForgeLogLines() {
        assertEquals("a_INFO fake", RoleExplorerResource.forLog("a\nINFO fake"));
        assertEquals("x__y", RoleExplorerResource.forLog("x\r\ny"));
    }

    // ---------------------------------------------------------------- entitlements of contained roles

    static final Application SAP = new Application("SAP"), AD = new Application("Active Directory");

    static Map<String, Object> node(Object list, String name) {
        for (Map<String, Object> n : list(list)) if (name.equals(n.get("name"))) return n;
        throw new AssertionError("no node " + name + " in " + names(list));
    }
    static List<Object> values(Object rows) { List<Object> v = new ArrayList<>(); for (Map<String, Object> r : list(rows)) v.add(r.get("value")); return v; }

    @Test
    void businessRoleShowsTheEntitlementsOfTheItRoleItRequires() throws Exception {
        itRead.profiles.add(new Profile(SAP, Filter.containsAll("groups", Arrays.asList("SAP_FI_READ", "SAP_CO_READ"))));
        Map<String, Object> r = api.getEntitlements(analyst.getId());

        assertEquals("Finance Analyst", ((Map<String, Object>) r.get("role")).get("name"));
        assertTrue(list(((Map<String, Object>) r.get("role")).get("entitlements")).isEmpty());
        Map<String, Object> it = node(r.get("contained"), "IT-SAP-Read");
        assertEquals("requires", it.get("relation"));
        assertEquals("it", it.get("type"));
        List<Map<String, Object>> rows = list(it.get("entitlements"));
        assertEquals(Arrays.asList("SAP_FI_READ", "SAP_CO_READ"), values(rows));
        assertEquals("SAP", rows.get(0).get("application"));
        assertEquals("groups", rows.get(0).get("attribute"));
        assertEquals("CONTAINS_ALL", rows.get(0).get("operation"));
        assertEquals("entitlement", rows.get(0).get("kind"));
        assertEquals(false, r.get("truncated"));
    }

    @Test
    void permittedRolesAreListedWithTheirOwnRelation() throws Exception {
        itRead.profiles.add(new Profile(SAP, Filter.eq("groups", "SAP_FI_READ")));
        Map<String, Object> it = node(api.getEntitlements(controller.getId()).get("contained"), "IT-SAP-Read");
        assertEquals("permits", it.get("relation"));
        assertEquals(Collections.singletonList("SAP_FI_READ"), values(it.get("entitlements")));
    }

    @Test
    void entitlementsOfInheritedAndNestedRolesAreIncluded() throws Exception {
        Bundle base = ctx.role("IT-AD-Base", "it");
        base.profiles.add(new Profile(AD, Filter.eq("memberOf", "CN=Staff,OU=Groups")));
        itRead.inheritance.add(base);
        itRead.profiles.add(new Profile(SAP, Filter.eq("groups", "SAP_FI_READ")));

        // Senior inherits Analyst, which requires IT-SAP-Read, which inherits IT-AD-Base.
        Map<String, Object> r = api.getEntitlements(senior.getId());
        Map<String, Object> a = node(r.get("contained"), "Finance Analyst");
        assertEquals("inherits", a.get("relation"));
        Map<String, Object> it = node(a.get("children"), "IT-SAP-Read");
        assertEquals("requires", it.get("relation"));
        Map<String, Object> b = node(it.get("children"), "IT-AD-Base");
        assertEquals("inherits", b.get("relation"));
        assertEquals(Collections.singletonList("CN=Staff,OU=Groups"), values(b.get("entitlements")));
        assertEquals("Active Directory", list(b.get("entitlements")).get(0).get("application"));
    }

    @Test
    void theRolesOwnProfilesAndPermissionsAreShown() throws Exception {
        Profile p = new Profile(SAP, Filter.eq("groups", "SAP_FI_READ"));
        p.permissions.add(new Permission("FI_TABLE", "read,write"));
        itRead.profiles.add(p);
        itRead.orProfiles = true;
        Map<String, Object> self = (Map<String, Object>) api.getEntitlements(itRead.getId()).get("role");
        assertEquals(true, self.get("orProfiles"));
        List<Map<String, Object>> rows = list(self.get("entitlements"));
        assertEquals(2, rows.size());
        assertEquals("permission", rows.get(1).get("kind"));
        assertEquals("FI_TABLE", rows.get(1).get("attribute"));
        assertEquals("read,write", rows.get(1).get("value"));
    }

    @Test
    void orAndNotProfilesAreFlattenedWithTheirLogic() throws Exception {
        itRead.profiles.add(new Profile(SAP,
                Filter.or(Filter.eq("groups", "A"), Filter.eq("groups", "B")),
                Filter.not(Filter.eq("groups", "SAP_ALL"))));
        List<Map<String, Object>> rows = list(((Map<String, Object>) api.getEntitlements(itRead.getId()).get("role")).get("entitlements"));
        assertEquals(Arrays.asList("A", "B", "SAP_ALL"), values(rows));
        assertEquals(true, rows.get(0).get("any"));
        assertEquals(false, rows.get(0).get("negated"));
        assertEquals(false, rows.get(2).get("any"));
        assertEquals(true, rows.get(2).get("negated"));
    }

    @Test
    void entitlementDisplayNamesComeFromTheCatalog() throws Exception {
        itRead.profiles.add(new Profile(AD, Filter.containsAll("memberOf", Arrays.asList("CN=FIN_RO,OU=G", "CN=Other,OU=G"))));
        ctx.entitlement(AD, "memberOf", "CN=FIN_RO,OU=G", "Finance read-only");
        ctx.entitlement(SAP, "memberOf", "CN=Other,OU=G", "wrong application");
        List<Map<String, Object>> rows = list(node(api.getEntitlements(analyst.getId()).get("contained"), "IT-SAP-Read").get("entitlements"));
        assertEquals("Finance read-only", rows.get(0).get("displayName"));
        assertNull(rows.get(1).get("displayName"), "catalog entry of another application must not match");
    }

    @Test
    void entitlementQueriesAreScopedAndOutOfScopeRolesAreLeftOut() throws Exception {
        Bundle hidden = ctx.role("IT-Hidden", "it");
        hidden.profiles.add(new Profile(SAP, Filter.eq("groups", "SECRET")));
        analyst.requirements.add(hidden);
        ctx.outOfScope.add(hidden.getId());
        itRead.profiles.add(new Profile(SAP, Filter.eq("groups", "SAP_FI_READ")));

        Map<String, Object> r = api.getEntitlements(analyst.getId());
        assertEquals(Collections.singletonList("IT-SAP-Read"), names(r.get("contained")));
        assertFalse(String.valueOf(r).contains("SECRET"));
        for (QueryOptions q : ctx.queries) assertTrue(q.scopeResults, "unscoped query: " + q.filters);

        ctx.outOfScope.add(analyst.getId());
        WebApplicationException e = assertThrows(WebApplicationException.class, () -> api.getEntitlements(analyst.getId()));
        assertEquals(404, status(e));
    }

    @Test
    void entitlementWalkMarksLoopsAndIsCapped() throws Exception {
        itRead.requirements.add(analyst); // loop: analyst -> itRead -> analyst
        Map<String, Object> it = node(api.getEntitlements(analyst.getId()).get("contained"), "IT-SAP-Read");
        Map<String, Object> loop = node(it.get("children"), "Finance Analyst");
        assertEquals(true, loop.get("cycle"));
        assertTrue(list(loop.get("children")).isEmpty());

        // Too many entitlement values: the response is cut and says so.
        List<String> many = new ArrayList<>();
        for (int i = 0; i < RoleExplorerResource.MAX_ENTITLEMENT_ROWS + 10; i++) many.add("G" + i);
        birthright.profiles.add(new Profile(AD, Filter.containsAll("memberOf", many)));
        Map<String, Object> r = api.getEntitlements(birthright.getId());
        assertEquals(true, r.get("truncated"));
        assertEquals(RoleExplorerResource.MAX_ENTITLEMENT_ROWS, list(((Map<String, Object>) r.get("role")).get("entitlements")).size());
    }
}

