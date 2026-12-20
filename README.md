# Role Explorer – IdentityIQ plugin

A full-page IdentityIQ plugin that answers four questions about any role:

1. **Who has it?** Identities with the role *assigned* (with how it was assigned: automatic
   assignment rule / birthright, access request, manual, etc., plus date and assigner) and
   identities where the role is *detected*.
2. **What is it part of?** For IT (or any) role: every role that requires it, permits it, or
   inherits it, walked all the way up to the top-level business / birthright roles, shown as a tree.
   The *Contains* tab shows the opposite direction.
3. **What are the criteria, and who else qualifies?** The role's assignment criteria are shown in plain language (a one-line summary in the header and a full breakdown of match terms, filters, populations, scripts and rules). For roles with assignment criteria (match list, filter, population,
   script or rule): active identities that match the criteria but do **not** have the role
   assigned yet, with a flag for those who already have the access detected. Export to CSV.
4. **Which entitlements does it carry?** The *Entitlements* tab lists the role's own entitlement
   profiles and, for every role it is directly connected to (roles it requires, permits or
   inherits from, of any type), that role's entitlements (application, attribute, value and the
   catalog display name), including the roles further down (inherited or required by those roles).
   Shows what is granted with the role versus what can only be requested, with search and CSV export.

## Build

```bash
IIQ_LIB=/opt/tomcat/webapps/identityiq/WEB-INF/lib ./build.sh
```

Produces `build/RoleExplorer-1.1.0.zip`. Requires only a JDK (8 or newer); works in Git Bash on Windows too.

## Install

1. In IdentityIQ: gear menu → **Plugins** → **New**, upload the zip.
2. The install creates the `ViewRoleExplorerPlugin` right and a `RoleExplorerUser` capability.
   System administrators have access already; give the capability to anyone else who needs it.
3. Open it from the user menu link **Role Explorer**, or go to
   `/identityiq/plugins/pluginPage.jsf?pn=RoleExplorer`.
   Deep links work: `...pn=RoleExplorer#role=<role id>&tab=identities`.

## Settings (Plugins → Role Explorer → Configure)

| Setting | Default | Meaning |
|---|---|---|
| `respectScopes` | true | Only show roles and identities inside the user's authorization scopes |
| `candidateMaxScan` | 20000 | Max active identities checked against assignment criteria per run (callers can only go lower) |
| `candidateMaxMatches` | 500 | Stop once this many unassigned matches are found (callers can only go lower) |

At most 2 criteria scans run at once on a server; more get HTTP 429.

## REST API

Base: `/identityiq/plugin/rest/roleexplorer` (all GET, require `ViewRoleExplorerPlugin`)

| Endpoint | Returns |
|---|---|
| `search?q=&type=&limit=` | roles matching name/display name, and all role types |
| `roles/{id}` | role details, counts, direct parents/children, full ancestor tree |
| `roles/{id}/identities?kind=assigned\|detected&q=&start=&limit=` | paged identities |
| `roles/{id}/candidates?maxScan=&maxMatches=` | identities that match the criteria but aren't assigned |
| `roles/{id}/entitlements` | entitlements of the role and of every role it contains (inherits / requires / permits), as a tree |

## Tests

```bash
./run-tests.sh
```

Runs 36 Java unit tests (against the IdentityIQ stand-ins in `test/stubs`, no IdentityIQ needed)
and 19 headless-browser UI tests (needs Node 18+ and Chrome/Chromium; set `CHROME_PATH` if it
isn't found). Test dependencies download into `test/.lib` and `test/ui/node_modules`, which
git ignores. See [SECURITY-REVIEW.md](SECURITY-REVIEW.md) for the security findings.

## Notes

* The criteria check uses IdentityIQ's own `Matchmaker`, so results are the same as the
  role assignment engine. Pure *population* criteria are pushed into the database query;
  other kinds evaluate identity by identity (the Hibernate cache is cleared every 100).
  On very large tenants, keep `candidateMaxScan` sensible.
* Relationships come from queries on `requirements`, `permits` and `inheritance`; the tree
  stops at 10 levels and marks loops.
* The UI is plain JavaScript and its CSS is scoped under `.rx-root`, so it does not affect
  other IdentityIQ pages.
