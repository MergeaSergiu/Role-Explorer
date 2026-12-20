package com.roleexplorer.rest;

import java.util.*;
import java.util.stream.Collectors;

import sailpoint.api.SailPointContext;
import sailpoint.object.*;

/** In-memory SailPointContext that understands the queries RoleExplorerResource makes. */
class FakeContext implements SailPointContext {
    final Map<String, Bundle> roles = new LinkedHashMap<>();
    final Map<String, Identity> identities = new LinkedHashMap<>();
    final Map<String, ManagedAttribute> catalog = new LinkedHashMap<>();
    /** Objects hidden from scoped queries (simulates IdentityIQ authorization scopes). */
    final Set<String> outOfScope = new HashSet<>();
    final List<QueryOptions> queries = new ArrayList<>();
    int decacheCalls;

    Bundle role(String id, String type) { Bundle b = new Bundle(id, id, type); roles.put(id, b); return b; }
    ManagedAttribute entitlement(Application app, String attr, String value, String displayName) {
        ManagedAttribute m = new ManagedAttribute(app, attr, value, displayName); catalog.put(m.getId(), m); return m;
    }
    Identity identity(String id) { Identity i = new Identity(id, id); i.displayName = id.toUpperCase(); identities.put(id, i); return i; }

    @SuppressWarnings("unchecked")
    private <T extends SailPointObject> Collection<T> all(Class<T> c) {
        if (c == ManagedAttribute.class) return (Collection<T>) catalog.values();
        return (Collection<T>) (c == Bundle.class ? roles.values() : identities.values());
    }

    @Override public <T extends SailPointObject> T getObjectById(Class<T> c, String id) {
        return all(c).stream().filter(o -> o.getId().equals(id)).findFirst().orElse(null);
    }
    @Override public <T extends SailPointObject> T getObjectByName(Class<T> c, String n) {
        return all(c).stream().filter(o -> n.equals(o.getName())).findFirst().orElse(null);
    }

    private <T extends SailPointObject> List<T> run(Class<T> c, QueryOptions q, boolean page) {
        queries.add(q);
        List<T> out = all(c).stream()
                .filter(o -> !(q.scopeResults && outOfScope.contains(o.getId())))
                .filter(o -> q.filters.stream().allMatch(f -> matches(o, f)))
                .sorted(Comparator.comparing(SailPointObject::getName))
                .collect(Collectors.toList());
        if (page) {
            int from = Math.min(q.firstRow, out.size());
            int to = q.resultLimit > 0 ? Math.min(out.size(), from + q.resultLimit) : out.size();
            out = out.subList(from, to);
        }
        return out;
    }

    @Override public <T extends SailPointObject> List<T> getObjects(Class<T> c, QueryOptions q) { return run(c, q, true); }
    @Override public <T extends SailPointObject> int countObjects(Class<T> c, QueryOptions q) { return run(c, q, false).size(); }

    @Override public <T extends SailPointObject> Iterator<Object[]> search(Class<T> c, QueryOptions q, String props) {
        String[] cols = props.split(",");
        List<Object[]> rows = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        for (T o : run(c, q, true)) {
            Object[] r = new Object[cols.length];
            for (int i = 0; i < cols.length; i++) r[i] = prop(o, cols[i].trim());
            if (q.distinct && !seen.add(Arrays.toString(r))) continue;
            rows.add(r);
        }
        return rows.iterator();
    }

    @Override public void decache(SailPointObject o) { decacheCalls++; }
    @Override public void decache() { decacheCalls++; }

    private static Object prop(SailPointObject o, String p) {
        switch (p) {
            case "id": return o.getId();
            case "name": return o.getName();
        }
        if (o instanceof Bundle) {
            Bundle b = (Bundle) o;
            switch (p) {
                case "displayName": return b.getDisplayName();
                case "type": return b.getType();
                case "disabled": return b.isDisabled();
            }
        } else if (o instanceof ManagedAttribute) {
            ManagedAttribute m = (ManagedAttribute) o;
            switch (p) {
                case "application.name": return m.getApplication().getName();
                case "attribute": return m.getAttribute();
                case "value": return m.getValue();
                case "displayName": return m.getDisplayName();
            }
        } else {
            Identity i = (Identity) o;
            switch (p) {
                case "displayName": return i.getDisplayName();
                case "inactive": return i.isInactive();
                case "workgroup": return i.isWorkgroup();
            }
            if (i.attributes.containsKey(p)) return i.attributes.get(p);
        }
        return null;
    }

    private static boolean ids(List<Bundle> list, Object id) { return list.stream().anyMatch(b -> b.getId().equals(id)); }

    static boolean matches(SailPointObject o, Filter f) {
        if ("OR".equals(f.op)) return f.children.stream().anyMatch(c -> matches(o, c));
        if ("AND".equals(f.op)) return f.children.stream().allMatch(c -> matches(o, c));
        if ("NOT".equals(f.op)) return !matches(o, f.children.get(0));
        if (o instanceof Bundle) {
            Bundle b = (Bundle) o;
            switch (f.property) {
                case "requirements.id": return ids(b.getRequirements(), f.value);
                case "permits.id": return ids(b.getPermits(), f.value);
                case "inheritance.id": return ids(b.getInheritance(), f.value);
            }
        } else if (o instanceof Identity) {
            Identity i = (Identity) o;
            switch (f.property) {
                case "assignedRoles.id": return ids(i.assignedRoles, f.value);
                case "bundles.id": return ids(i.bundles, f.value);
            }
        }
        Object v = prop(o, f.property);
        if ("IN".equals(f.op)) return ((Collection<?>) f.value).contains(v);
        if ("LIKE".equals(f.op)) {
            return v != null && v.toString().toLowerCase().contains(f.value.toString().toLowerCase());
        }
        return Objects.equals(v, f.value);
    }
}
