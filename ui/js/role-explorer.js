/*
 * Role Explorer - IdentityIQ plugin UI.
 * Plain JavaScript, no framework, so it does not clash with IdentityIQ's own libraries.
 */
(function () {
  'use strict';

  var root = document.getElementById('rx-root');
  if (!root) return;

  var REST = root.getAttribute('data-rest-base') ||
    (((window.SailPoint && SailPoint.CONTEXT_PATH) || '/identityiq') + '/plugin/rest/roleexplorer');

  var TABS = [
    { id: 'partof', label: 'Part of' },
    { id: 'contains', label: 'Contains' },
    { id: 'entitlements', label: 'Entitlements' },
    { id: 'identities', label: 'Identities' },
    { id: 'criteria', label: 'Assignment criteria' }
  ];

  var RELATION_LABEL = { requires: 'required by', permits: 'permitted by', inherits: 'inherited by' };
  // Downward relations, as seen from the role that contains the other one.
  var CONTAINS_LABEL = { inherits: 'Inherits from', requires: 'Requires', permits: 'Permits' };
  var CONTAINS_HINT = {
    inherits: function (p) { return 'Its entitlements are part of ' + p + '.'; },
    requires: function (p) { return 'Granted together with ' + p + '.'; },
    permits: function (p) { return 'Can be requested by people who have ' + p + '.'; }
  };

  var state = {
    query: '', type: '', types: [], results: [],
    role: null, tab: 'partof',
    idKind: 'assigned', idFilter: '', idStart: 0, idPage: 25, idData: null,
    candidates: null, candidatesLoading: false,
    entData: null, entLoading: false, entFilter: ''
  };

  // ---------------------------------------------------------------- utils

  function api(path, params) {
    var qs = [];
    if (params) {
      Object.keys(params).forEach(function (k) {
        if (params[k] !== undefined && params[k] !== null && params[k] !== '') {
          qs.push(encodeURIComponent(k) + '=' + encodeURIComponent(params[k]));
        }
      });
    }
    var headers = { 'Accept': 'application/json' };
    if (window.PluginHelper && PluginHelper.getCsrfToken) headers['X-XSRF-TOKEN'] = PluginHelper.getCsrfToken();
    return fetch(REST + '/' + path + (qs.length ? '?' + qs.join('&') : ''), {
      credentials: 'same-origin', headers: headers
    }).then(function (r) {
      if (!r.ok) {
        return r.text().then(function (t) {
          var msg = r.statusText;
          try { msg = JSON.parse(t).message || msg; } catch (ignore) { /* not JSON: keep the status text */ }
          throw new Error(msg || ('HTTP ' + r.status));
        });
      }
      return r.json();
    });
  }

  function h(tag, attrs) {
    var el = document.createElement(tag);
    if (attrs) {
      Object.keys(attrs).forEach(function (k) {
        var v = attrs[k];
        if (v === null || v === undefined || v === false) return;
        if (k === 'class') el.className = v;
        else if (k === 'text') el.textContent = v;
        else if (k.indexOf('on') === 0) el.addEventListener(k.substring(2), v);
        else el.setAttribute(k, v === true ? '' : v);
      });
    }
    for (var i = 2; i < arguments.length; i++) append(el, arguments[i]);
    return el;
  }

  function append(el) {
    for (var i = 1; i < arguments.length; i++) {
      var child = arguments[i];
      if (child === null || child === undefined || child === false) continue;
      if (Array.isArray(child)) { child.forEach(function (c) { append(el, c); }); continue; }
      el.appendChild(typeof child === 'string' || typeof child === 'number' ? document.createTextNode(String(child)) : child);
    }
  }

  function fmtDate(v) {
    if (!v) return '';
    var d = new Date(v);
    return isNaN(d.getTime()) ? String(v) : d.toLocaleDateString(undefined, { year: 'numeric', month: 'short', day: 'numeric' });
  }

  function typeClass(type) {
    var t = (type || 'other').toLowerCase();
    if (t.indexOf('birth') >= 0) return 'rx-type-birthright';
    if (t.indexOf('business') >= 0) return 'rx-type-business';
    if (t === 'it' || t.indexOf('it_') === 0 || t.indexOf('technical') >= 0) return 'rx-type-it';
    if (t.indexOf('org') >= 0) return 'rx-type-org';
    if (t.indexOf('entitlement') >= 0) return 'rx-type-ent';
    return 'rx-type-other';
  }

  function typeBadge(type) {
    return h('span', { class: 'rx-badge ' + typeClass(type), text: type || 'role' });
  }

  function roleLink(r) {
    return h('a', { href: '#', class: 'rx-rolelink', onclick: function (e) { e.preventDefault(); openRole(r.id); } },
      r.displayName || r.name);
  }

  function sourceBadge(row) {
    if (!row.source) return h('span', { class: 'rx-muted', text: '—' });
    var cls = /rule/i.test(row.source) ? 'rx-src-auto' : /lcm|batch/i.test(row.source) ? 'rx-src-request' : 'rx-src-manual';
    return h('span', { class: 'rx-badge ' + cls, text: row.sourceLabel || row.source });
  }

  // Spreadsheet apps run cells that start with = + - @ (or a tab / CR) as formulas, so an identity
  // or role name like "=HYPERLINK(...)" could execute when the export is opened. Prefix those with '.
  function csvCell(v) {
    v = v === null || v === undefined ? '' : String(v);
    if (/^[=+\-@\t\r]/.test(v)) v = "'" + v;
    return /[",\n\r]/.test(v) ? '"' + v.replace(/"/g, '""') + '"' : v;
  }

  function csvText(header, rows) {
    return [header.map(csvCell).join(',')].concat(rows.map(function (r) { return r.map(csvCell).join(','); })).join('\r\n');
  }

  function csv(filename, header, rows) {
    var text = csvText(header, rows);
    var a = h('a', { href: URL.createObjectURL(new Blob(['\ufeff' + text], { type: 'text/csv;charset=utf-8' })), download: filename.replace(/[^\w.\-]+/g, '_') });
    document.body.appendChild(a); a.click(); a.remove();
  }

  function setHash() {
    var parts = [];
    if (state.role) parts.push('role=' + encodeURIComponent(state.role.id));
    if (state.tab) parts.push('tab=' + state.tab);
    history.replaceState(null, '', '#' + parts.join('&'));
  }

  function readHash() {
    var out = {};
    (location.hash || '').replace(/^#/, '').split('&').forEach(function (p) {
      var kv = p.split('='); if (kv[0]) out[kv[0]] = decodeURIComponent(kv[1] || '');
    });
    return out;
  }

  // ---------------------------------------------------------------- actions

  var searchTimer, idTimer, refocus = false;
  function search() {
    api('search', { q: state.query, type: state.type, limit: 100 }).then(function (d) {
      state.results = d.roles || [];
      if (d.types && d.types.length) state.types = d.types;
      renderSidebar();
    }).catch(showError);
  }

  function openRole(id, tab, runCandidates) {
    api('roles/' + encodeURIComponent(id)).then(function (role) {
      state.role = role;
      state.tab = tab || 'partof';
      state.idKind = 'assigned'; state.idFilter = ''; state.idStart = 0; state.idData = null;
      state.candidates = null; state.candFilter = '';
      state.entData = null; state.entLoading = false; state.entFilter = '';
      setHash();
      renderSidebar();
      renderMain();
      if (state.tab === 'identities') loadIdentities();
      if (state.tab === 'entitlements') loadEntitlements();
      if (state.tab === 'criteria' && runCandidates) loadCandidates();
    }).catch(showError);
  }

  function loadIdentities() {
    var r = state.role;
    api('roles/' + encodeURIComponent(r.id) + '/identities',
      { kind: state.idKind, q: state.idFilter, start: state.idStart, limit: state.idPage })
      .then(function (d) {
        state.idData = d; renderMain();
        if (refocus) { refocus = false; var el = document.getElementById('rx-idsearch'); if (el) { el.focus(); el.setSelectionRange(el.value.length, el.value.length); } }
      }).catch(showError);
  }

  function loadCandidates() {
    state.candidatesLoading = true; renderMain();
    api('roles/' + encodeURIComponent(state.role.id) + '/candidates').then(function (d) {
      state.candidates = d; state.candidatesLoading = false; renderMain();
    }).catch(function (e) { state.candidatesLoading = false; showError(e); renderMain(); });
  }

  function loadEntitlements() {
    var id = state.role.id;
    state.entLoading = true; renderMain();
    api('roles/' + encodeURIComponent(id) + '/entitlements').then(function (d) {
      if (!state.role || state.role.id !== id) return;
      state.entData = d; state.entLoading = false; renderMain();
    }).catch(function (e) { state.entLoading = false; showError(e); renderMain(); });
  }

  function showError(e) {
    var bar = document.getElementById('rx-error');
    if (bar) { bar.textContent = 'Something went wrong: ' + (e && e.message ? e.message : e); bar.style.display = 'block'; }
  }

  // ---------------------------------------------------------------- render: shell

  var sidebar, main;

  function renderShell() {
    root.innerHTML = '';
    sidebar = h('aside', { class: 'rx-sidebar' });
    main = h('section', { class: 'rx-main' });
    append(root, [
      h('header', { class: 'rx-header' },
        h('div', null,
          h('h1', { text: 'Role Explorer' }),
          h('p', { class: 'rx-sub', text: 'Who has a role, which roles contain it, and who else qualifies for it.' }))),
      h('div', { id: 'rx-error', class: 'rx-error' }),
      h('div', { class: 'rx-layout' }, sidebar, main)
    ]);
  }

  function renderSidebar() {
    sidebar.innerHTML = '';
    var input = h('input', {
      class: 'rx-input', type: 'search', placeholder: 'Search roles by name…', value: state.query,
      oninput: function (e) { state.query = e.target.value; clearTimeout(searchTimer); searchTimer = setTimeout(search, 250); }
    });
    var select = h('select', { class: 'rx-input', onchange: function (e) { state.type = e.target.value; search(); } },
      h('option', { value: '', text: 'All role types' }),
      state.types.map(function (t) { return h('option', { value: t, text: t, selected: t === state.type }); }));
    var list = h('ul', { class: 'rx-results' },
      state.results.length ? state.results.map(function (r) {
        return h('li', {
          class: 'rx-result' + (state.role && state.role.id === r.id ? ' rx-active' : ''),
          onclick: function () { openRole(r.id); }
        },
          h('span', { class: 'rx-result-name', text: r.displayName || r.name }),
          typeBadge(r.type),
          r.disabled ? h('span', { class: 'rx-badge rx-disabled', text: 'disabled' }) : null);
      }) : h('li', { class: 'rx-empty', text: 'No roles found.' }));
    append(sidebar, [input, select, h('div', { class: 'rx-count', text: state.results.length + ' roles' }), list]);
    var focused = document.activeElement;
    if (!focused || focused === document.body) input.focus();
  }

  // ---------------------------------------------------------------- render: main

  function renderMain() {
    main.innerHTML = '';
    var r = state.role;
    if (!r) {
      append(main, h('div', { class: 'rx-placeholder' },
        h('h2', { text: 'Pick a role on the left' }),
        h('p', { text: 'You will see who it is assigned to, which business or birthright roles include it, and which identities match its assignment criteria but do not have it yet.' })));
      return;
    }

    var parentCount = r.requiredBy.length + r.permittedBy.length + r.inheritedBy.length;
    var childCount = r.requires.length + r.permits.length + r.inheritsFrom.length;

    append(main, h('div', { class: 'rx-card rx-rolehead' },
      h('div', { class: 'rx-rolehead-top' },
        h('h2', { text: r.displayName || r.name }),
        typeBadge(r.type),
        r.disabled ? h('span', { class: 'rx-badge rx-disabled', text: 'disabled' }) : null,
        r.hasSelector ? h('span', { class: 'rx-badge rx-src-auto', text: 'has assignment criteria' }) : null),
      h('div', { class: 'rx-meta' },
        h('span', null, h('b', { text: 'Technical name ' }), r.name),
        r.owner ? h('span', null, h('b', { text: 'Owner ' }), r.owner) : null),
      r.description ? h('p', { class: 'rx-desc', text: r.description }) : null,
      r.hasSelector ? h('div', { class: 'rx-critline' },
        h('b', { text: 'Assigned automatically when: ' }),
        h('a', { href: '#', class: 'rx-rolelink', onclick: function (e) { e.preventDefault(); switchTab('criteria'); } },
          criteriaSummary(r) || 'see assignment criteria')) : null,
      h('div', { class: 'rx-stats' },
        stat(r.assignedCount, 'assigned identities', 'identities', 'assigned'),
        stat(r.detectedCount, 'identities with it detected', 'identities', 'detected'),
        stat(parentCount, 'roles it is part of', 'partof'),
        stat(childCount, 'roles it contains', 'contains'))));

    append(main, h('nav', { class: 'rx-tabs' }, TABS.map(function (t) {
      return h('button', {
        class: 'rx-tab' + (state.tab === t.id ? ' rx-tab-active' : ''),
        onclick: function () { switchTab(t.id); }
      }, t.label);
    })));

    var body = h('div', { class: 'rx-card rx-tabbody' });
    append(main, body);
    if (state.tab === 'partof') renderPartOf(body, r);
    else if (state.tab === 'contains') renderContains(body, r);
    else if (state.tab === 'entitlements') renderEntitlements(body, r);
    else if (state.tab === 'identities') renderIdentities(body, r);
    else renderCriteria(body, r);
  }

  function stat(n, label, tab, kind) {
    return h('button', {
      class: 'rx-stat', onclick: function () {
        if (kind) { state.idKind = kind; state.idStart = 0; state.idData = null; }
        switchTab(tab);
      }
    }, h('span', { class: 'rx-stat-n', text: String(n) }), h('span', { class: 'rx-stat-l', text: label }));
  }

  function switchTab(id) {
    state.tab = id; setHash(); renderMain();
    if (id === 'identities') loadIdentities();
    if (id === 'entitlements' && !state.entData && !state.entLoading) loadEntitlements();
  }

  // Part of -------------------------------------------------------------

  function renderPartOf(body, r) {
    var roots = [];
    (function collect(nodes) {
      nodes.forEach(function (n) {
        if (!n.children || !n.children.length) { if (!roots.some(function (x) { return x.id === n.id; })) roots.push(n); }
        else collect(n.children);
      });
    })(r.ancestors || []);

    if (!r.ancestors || !r.ancestors.length) {
      append(body, h('p', { class: 'rx-empty', text: 'No other role requires, permits or inherits this role. It is a top-level role.' }));
      return;
    }

    append(body, h('h3', { text: 'Top-level roles that include it (' + roots.length + ')' }),
      h('div', { class: 'rx-chips' }, roots.map(function (n) {
        return h('span', { class: 'rx-chip' }, roleLink(n), typeBadge(n.type));
      })),
      h('h3', { text: 'Full path up the role model' }),
      h('p', { class: 'rx-hint', text: 'Read from the top: “' + (r.displayName || r.name) + '” is required by, permitted by or inherited by each role below it.' }),
      h('div', { class: 'rx-tree' },
        h('div', { class: 'rx-node rx-node-self' }, h('b', { text: r.displayName || r.name }), typeBadge(r.type)),
        tree(r.ancestors)));
  }

  function tree(nodes) {
    return h('ul', null, nodes.map(function (n) {
      return h('li', null,
        h('div', { class: 'rx-node' },
          h('span', { class: 'rx-rel rx-rel-' + n.relation, text: RELATION_LABEL[n.relation] || n.relation }),
          roleLink(n), typeBadge(n.type),
          n.cycle ? h('span', { class: 'rx-badge rx-disabled', text: 'loop' }) : null),
        n.children && n.children.length ? tree(n.children) : null);
    }));
  }

  // Contains ------------------------------------------------------------

  function renderContains(body, r) {
    function group(title, hint, roles) {
      return h('div', { class: 'rx-group' },
        h('h3', { text: title + ' (' + roles.length + ')' }),
        h('p', { class: 'rx-hint', text: hint }),
        roles.length ? h('table', { class: 'rx-table' },
          h('thead', null, h('tr', null, h('th', { text: 'Role' }), h('th', { text: 'Type' }), h('th', { text: 'Assignment criteria' }))),
          h('tbody', null, roles.map(function (x) {
            return h('tr', null, h('td', null, roleLink(x)), h('td', null, typeBadge(x.type)),
              h('td', { text: x.hasSelector ? 'Yes' : '' }));
          }))) : h('p', { class: 'rx-empty', text: 'None.' }));
    }
    if (r.requires.length + r.permits.length + r.inheritsFrom.length) {
      append(body, h('div', { class: 'rx-toolbar rx-toolbar-end' },
        h('button', { class: 'rx-btn rx-btn-ghost', text: 'Show the entitlements of these roles', onclick: function () { switchTab('entitlements'); } })));
    }
    append(body,
      group('Required roles', 'Granted automatically to everyone who gets this role.', r.requires),
      group('Permitted roles', 'Can be requested by people who have this role.', r.permits),
      group('Inherits from', 'Parent roles in the role hierarchy.', r.inheritsFrom));
  }


  // Entitlements ----------------------------------------------------------

  var OP_LABEL = { EQ: 'equals', CONTAINS_ALL: 'has', IN: 'one of', NE: 'not equal', LIKE: 'like',
    NOTNULL: 'has any value', ISNULL: 'has no value', RIGHTS: 'rights' };

  /** Every entitlement row in the answer, with the role it comes from and the path down to it. */
  function entRows(d) {
    var out = [];
    (d.role.entitlements || []).forEach(function (e) { out.push({ e: e, role: d.role, path: [], granted: true }); });
    (function walk(nodes, path, granted) {
      (nodes || []).forEach(function (n) {
        var g = granted && n.relation !== 'permits';
        var p = path.concat([n]);
        (n.entitlements || []).forEach(function (e) { out.push({ e: e, role: n, path: p, granted: g }); });
        walk(n.children, p, g);
      });
    })(d.contained, [], true);
    return out;
  }

  function entKey(e) { return [e.kind, e.application, e.attribute, e.value].join('\u0000'); }

  function entMatches(e, f) {
    return !f || [e.application, e.attribute, e.value, e.displayName].some(function (v) {
      return v && String(v).toLowerCase().indexOf(f) >= 0;
    });
  }

  function countNodes(nodes) {
    var n = 0;
    (nodes || []).forEach(function (x) { n += 1 + countNodes(x.children); });
    return n;
  }

  function matchLabel(e) {
    var parts = [];
    if (e.negated) parts.push('must NOT have');
    parts.push(OP_LABEL[e.operation] || (e.operation || '').toLowerCase());
    if (e.any) parts.push('(any of)');
    return parts.join(' ');
  }

  function entTable(rows) {
    return h('table', { class: 'rx-table rx-enttable' },
      h('thead', null, h('tr', null, h('th', { text: 'Application' }), h('th', { text: 'Attribute' }), h('th', { text: 'Entitlement' }), h('th', { text: 'Match' }))),
      h('tbody', null, rows.map(function (e) {
        var valueCell = e.displayName
          ? h('td', null, h('div', { class: 'rx-idname', text: e.displayName }), h('div', { class: 'rx-entval rx-muted', text: e.value }))
          : h('td', null, h('span', { class: 'rx-entval', text: e.value === null || e.value === undefined ? '—' : e.value }));
        return h('tr', { class: e.negated ? 'rx-ent-negated' : null },
          h('td', null, h('span', { class: 'rx-badge rx-type-ent', text: e.application || '—' })),
          h('td', null, e.kind === 'permission'
            ? [h('span', { class: 'rx-muted', text: 'Permission on ' }), h('span', { class: 'rx-cond-attr', text: e.attribute || '' })]
            : h('span', { class: 'rx-cond-attr', text: e.kind === 'expression' ? 'filter' : (e.attribute || '') })),
          valueCell,
          h('td', { class: 'rx-muted', text: e.kind === 'expression' ? 'as written' : matchLabel(e) }));
      })));
  }

  /** True when the node, or anything below it, has a row that passes the filter. */
  function nodeHasMatch(n, f) {
    return (n.entitlements || []).some(function (e) { return entMatches(e, f); }) ||
      (n.children || []).some(function (c) { return nodeHasMatch(c, f); });
  }

  function entRoleCard(n, f, depth, via) {
    var rows = (n.entitlements || []).filter(function (e) { return entMatches(e, f); });
    var kids = (n.children || []).filter(function (c) { return !f || nodeHasMatch(c, f); });
    var below = countNodes(n.children);
    return h('details', { class: 'rx-entrole rx-entrole-' + n.relation + (depth ? ' rx-entrole-nested' : ''), open: true },
      h('summary', null,
        h('span', { class: 'rx-badge rx-rel-badge rx-rel-badge-' + n.relation, text: CONTAINS_LABEL[n.relation] || n.relation }),
        roleLink(n), typeBadge(n.type),
        n.disabled ? h('span', { class: 'rx-badge rx-disabled', text: 'disabled' }) : null,
        n.cycle ? h('span', { class: 'rx-badge rx-disabled', text: 'loop' }) : null,
        h('span', { class: 'rx-muted rx-entcount', text: (n.entitlements || []).length + ' entitlement' + ((n.entitlements || []).length === 1 ? '' : 's') +
          (below ? ' · ' + below + ' role' + (below === 1 ? '' : 's') + ' below it' : '') })),
      h('div', { class: 'rx-entrole-body' },
        h('p', { class: 'rx-hint', text: (CONTAINS_HINT[n.relation] ? CONTAINS_HINT[n.relation](via ? '“' + via[via.length - 1] + '”' : 'this role') : '') +
          (via ? ' Path: ' + via.join(' › ') + ' › ' + (n.displayName || n.name) + '.' : '') +
          (n.orProfiles ? ' A person matches this role when any one of its profiles matches.' : '') }),
        n.cycle ? h('p', { class: 'rx-empty', text: 'This role already appears higher up in this list (a loop in the role model).' })
          : rows.length ? entTable(rows)
          : h('p', { class: 'rx-empty', text: f && (n.entitlements || []).length ? 'No entitlement of this role matches the search.' : 'This role has no entitlement profiles of its own.' }),
        kids.length ? h('div', { class: 'rx-entchildren' }, kids.map(function (c) {
          return entRoleCard(c, f, depth + 1, (via || [state.role.displayName || state.role.name]).concat([n.displayName || n.name]));
        })) : null));
  }

  function renderEntitlements(body, r) {
    var d = state.entData;
    if (!d) {
      append(body, h('p', { class: 'rx-hint', text: state.entLoading ? 'Loading entitlements…' : '' }),
        state.entLoading ? null : h('button', { class: 'rx-btn', text: 'Load entitlements', onclick: loadEntitlements }));
      return;
    }
    var all = entRows(d);
    var granted = {}, requestable = {}, apps = {};
    all.forEach(function (x) {
      if (x.e.kind === 'expression' || x.e.negated) return;
      if (x.granted) granted[entKey(x.e)] = true; else requestable[entKey(x.e)] = true;
      if (x.e.application) apps[x.e.application] = true;
    });
    Object.keys(granted).forEach(function (k) { delete requestable[k]; });
    var n = function (o) { return Object.keys(o).length; };

    append(body, h('div', { class: 'rx-summary' },
      h('div', { class: 'rx-sumbox' }, h('span', { class: 'rx-stat-n', text: String(n(granted)) }), h('span', { class: 'rx-stat-l', text: 'entitlements granted with this role' })),
      h('div', { class: 'rx-sumbox' }, h('span', { class: 'rx-stat-n', text: String(n(requestable)) }), h('span', { class: 'rx-stat-l', text: 'more can be requested (permitted roles)' })),
      h('div', { class: 'rx-sumbox' }, h('span', { class: 'rx-stat-n', text: String(n(apps)) }), h('span', { class: 'rx-stat-l', text: 'applications' })),
      h('div', { class: 'rx-sumbox' }, h('span', { class: 'rx-stat-n', text: String(countNodes(d.contained)) }), h('span', { class: 'rx-stat-l', text: 'roles it contains' }))));
    if (d.truncated) append(body, h('p', { class: 'rx-warn', text: 'The role model below this role is very large, so this list is cut off. Open one of the roles below to see the rest.' }));

    var f = (state.entFilter || '').toLowerCase();
    var shown = all.filter(function (x) { return entMatches(x.e, f); });
    append(body, h('div', { class: 'rx-toolbar' },
      h('input', {
        class: 'rx-input rx-input-sm', id: 'rx-entsearch', type: 'search', placeholder: 'Search application, attribute or value…', value: state.entFilter || '',
        oninput: function (e) {
          state.entFilter = e.target.value; renderMain();
          var el = document.getElementById('rx-entsearch'); if (el) { el.focus(); el.setSelectionRange(el.value.length, el.value.length); }
        }
      }),
      h('span', { class: 'rx-muted', text: f ? shown.length + ' of ' + all.length + ' shown' : '' }),
      h('button', {
        class: 'rx-btn rx-btn-ghost', text: 'Export to CSV', onclick: function () {
          csv((r.name + '-entitlements.csv').replace(/\s+/g, '_'),
            ['Role', 'Role type', 'How it is connected', 'Granted or requestable', 'Application', 'Attribute', 'Value', 'Display name', 'Match'],
            shown.map(function (x) {
              var how = x.path.length ? x.path.map(function (p) { return (CONTAINS_LABEL[p.relation] || p.relation) + ' ' + (p.displayName || p.name); }).join(' > ') : 'This role';
              return [x.role.displayName || x.role.name, x.role.type, how, x.granted ? 'Granted' : 'Requestable',
                x.e.application, x.e.kind === 'permission' ? 'Permission on ' + x.e.attribute : x.e.attribute, x.e.value, x.e.displayName,
                x.e.kind === 'expression' ? 'as written' : matchLabel(x.e)];
            }));
        }
      })));

    var own = (d.role.entitlements || []).filter(function (e) { return entMatches(e, f); });
    append(body, h('h3', { text: 'Granted directly by this role (' + (d.role.entitlements || []).length + ')' }));
    if (d.role.orProfiles) append(body, h('p', { class: 'rx-hint', text: 'A person matches this role when any one of its profiles matches.' }));
    append(body, own.length ? entTable(own)
      : h('p', { class: 'rx-empty', text: f && (d.role.entitlements || []).length ? 'No entitlement of this role matches the search.' : 'This role has no entitlement profiles of its own.' }));

    var direct = (d.contained || []).filter(function (c) { return !f || nodeHasMatch(c, f); });
    append(body, h('h3', { text: 'Through the roles it is directly connected to (' + (d.contained || []).length + ')' }),
      h('p', { class: 'rx-hint', text: 'Each role this role inherits from, requires or permits, with its entitlements and the roles below it.' }));
    append(body, direct.length ? h('div', { class: 'rx-entlist' }, direct.map(function (c) { return entRoleCard(c, f, 0, null); }))
      : h('p', { class: 'rx-empty', text: (d.contained || []).length ? 'No connected role has an entitlement that matches the search.' : 'This role does not inherit from, require or permit any other role.' }));
  }

  // Identities ----------------------------------------------------------

  function renderIdentities(body, r) {
    var d = state.idData;
    var toolbar = h('div', { class: 'rx-toolbar' },
      h('div', { class: 'rx-seg' },
        segBtn('assigned', 'Assigned (' + r.assignedCount + ')'),
        segBtn('detected', 'Detected (' + r.detectedCount + ')')),
      h('input', {
        class: 'rx-input rx-input-sm', id: 'rx-idsearch', type: 'search', placeholder: 'Search an identity by name…', value: state.idFilter,
        oninput: function (e) {
          state.idFilter = e.target.value; state.idStart = 0;
          clearTimeout(idTimer); idTimer = setTimeout(function () { refocus = true; loadIdentities(); }, 300);
        }
      }),
      d && d.identities.length ? h('button', {
        class: 'rx-btn rx-btn-ghost', text: 'Export page to CSV', onclick: function () {
          csv((r.name + '-' + state.idKind + '.csv').replace(/\s+/g, '_'),
            ['Identity', 'Display name', 'Department', 'Manager', 'How assigned', 'Assigned on', 'Assigned by'],
            d.identities.map(function (i) { return [i.name, i.displayName, i.department, i.manager, i.sourceLabel, fmtDate(i.assignedOn), i.assigner]; }));
        }
      }) : null);
    append(body, toolbar);

    if (!d) { append(body, h('p', { class: 'rx-muted', text: 'Loading…' })); return; }
    if (!d.identities.length) {
      append(body, h('p', { class: 'rx-empty', text: state.idFilter ? 'No identity matching “' + state.idFilter + '” has this role ' + state.idKind + '.' :
        state.idKind === 'assigned' ? 'Nobody has this role assigned.' : 'Nobody has this role detected.' }));
      return;
    }

    var assigned = d.kind === 'assigned';
    append(body, h('table', { class: 'rx-table' },
      h('thead', null, h('tr', null,
        h('th', { text: 'Identity' }), h('th', { text: 'Department' }), h('th', { text: 'Manager' }),
        assigned ? h('th', { text: 'How it was assigned' }) : null,
        assigned ? h('th', { text: 'Assigned on' }) : null,
        assigned ? h('th', { text: 'Assigned by' }) : null)),
      h('tbody', null, d.identities.map(function (i) {
        return h('tr', null,
          h('td', null, h('div', { class: 'rx-idname', text: i.displayName }), h('div', { class: 'rx-muted', text: i.name })),
          h('td', { text: i.department || '' }), h('td', { text: i.manager || '' }),
          assigned ? h('td', null, sourceBadge(i)) : null,
          assigned ? h('td', { text: fmtDate(i.assignedOn) }) : null,
          assigned ? h('td', { text: i.assigner || '' }) : null);
      }))));

    var end = Math.min(d.start + d.identities.length, d.total);
    append(body, h('div', { class: 'rx-pager' },
      h('span', { class: 'rx-muted', text: (d.start + 1) + '–' + end + ' of ' + d.total }),
      h('button', { class: 'rx-btn rx-btn-ghost', disabled: d.start === 0, text: '‹ Previous', onclick: function () { state.idStart = Math.max(0, d.start - state.idPage); loadIdentities(); } }),
      h('button', { class: 'rx-btn rx-btn-ghost', disabled: end >= d.total, text: 'Next ›', onclick: function () { state.idStart = d.start + state.idPage; loadIdentities(); } })));
  }

  function segBtn(kind, label) {
    return h('button', {
      class: 'rx-segbtn' + (state.idKind === kind ? ' rx-seg-active' : ''),
      onclick: function () { state.idKind = kind; state.idStart = 0; state.idData = null; renderMain(); loadIdentities(); }
    }, label);
  }

  // Assignment criteria -------------------------------------------------

  // Assignment criteria: parse the IdentitySelector XML into something readable -------

  var OPS = { EQ: 'is', NE: 'is not', LT: '<', GT: '>', LE: '≤', GE: '≥', IN: 'is one of', ISNULL: 'is empty',
    NOTNULL: 'is not empty', ISEMPTY: 'is empty', CONTAINS_ALL: 'contains all of', NOT: 'not' };
  var LIKE = { START: 'starts with', END: 'ends with', ANYWHERE: 'contains', EXACT: 'is' };

  function kids(el, name) {
    return Array.prototype.filter.call(el ? el.children : [], function (c) { return !name || c.tagName === name; });
  }
  function refName(el, wrapper) {
    var w = kids(el, wrapper)[0];
    var ref = w && (kids(w, 'Reference')[0]);
    return ref ? ref.getAttribute('name') : null;
  }
  function valueOf(f) {
    if (f.hasAttribute('value')) return f.getAttribute('value');
    var v = kids(f, 'Value')[0];
    if (!v) return '';
    var vals = v.querySelectorAll('String, Integer, Boolean, Long, Date');
    return vals.length ? Array.prototype.map.call(vals, function (x) { return x.textContent; }).join(', ') : v.textContent.trim();
  }

  function parseMatchTerm(t) {
    if (t.getAttribute('container') === 'true' || kids(t, 'MatchTerm').length) {
      return { group: t.getAttribute('and') === 'true' ? 'ALL' : 'ANY', items: kids(t, 'MatchTerm').map(parseMatchTerm) };
    }
    return { app: refName(t, 'ApplicationRef'), attr: t.getAttribute('name'), op: 'is', value: t.getAttribute('value'),
      permission: t.getAttribute('permission') === 'true' };
  }

  function parseFilter(f, apps) {
    if (f.tagName === 'CompositeFilter') {
      var op = (f.getAttribute('operation') || 'AND').toUpperCase();
      var items = kids(f).filter(function (c) { return c.tagName === 'Filter' || c.tagName === 'CompositeFilter'; })
        .map(function (c) { return parseFilter(c, apps); });
      return { group: op === 'OR' ? 'ANY' : op === 'NOT' ? 'NONE' : 'ALL', items: items };
    }
    var prop = f.getAttribute('property') || '', app = null;
    var m = /^(\d+):(.*)$/.exec(prop) || /^([^:]+):(.*)$/.exec(prop);
    if (m) { app = /^\d+$/.test(m[1]) ? (apps[+m[1]] || m[1]) : m[1]; prop = m[2]; }
    var opName = (f.getAttribute('operation') || 'EQ').toUpperCase();
    var op = opName === 'LIKE' ? LIKE[(f.getAttribute('matchMode') || 'ANYWHERE').toUpperCase()] || 'like' : OPS[opName] || opName;
    return { app: app, attr: prop, op: op, value: /NULL|EMPTY/.test(opName) ? '' : valueOf(f),
      ignoreCase: f.getAttribute('ignoreCase') === 'true' };
  }

  function parseSelector(r) {
    var sections = [];
    if (!r.selectorXml || !window.DOMParser) return sections;
    var doc = new DOMParser().parseFromString(r.selectorXml.replace(/<!DOCTYPE[^\[>]*(\[[\s\S]*?\])?\s*>/i, ''), 'application/xml');
    var sel = doc.getElementsByTagName('IdentitySelector')[0];
    if (!sel || doc.getElementsByTagName('parsererror').length) return sections;

    var me = kids(sel, 'MatchExpression')[0];
    if (me) {
      sections.push({ kind: 'Attribute match', app: refName(me, 'ApplicationRef'),
        tree: { group: me.getAttribute('and') === 'true' ? 'ALL' : 'ANY', items: kids(me, 'MatchTerm').map(parseMatchTerm) } });
    }
    var cf = kids(sel, 'CompoundFilter')[0];
    if (cf) {
      var appsEl = kids(cf, 'Applications')[0];
      var apps = appsEl ? kids(appsEl, 'Reference').map(function (x) { return x.getAttribute('name'); }) : [];
      var top = kids(cf).filter(function (c) { return c.tagName === 'Filter' || c.tagName === 'CompositeFilter'; })[0];
      var tree = top ? parseFilter(top, apps) : { group: 'ALL', items: [] };
      if (!tree.group) tree = { group: 'ALL', items: [tree] };
      sections.push({ kind: 'Filter', apps: apps, tree: tree });
    }
    if (kids(sel, 'PopulationRef').length || r.populationName) {
      sections.push({ kind: 'Population', name: r.populationName || refName(sel, 'PopulationRef'), filter: r.populationFilter });
    }
    var script = kids(sel, 'Script')[0];
    if (script) {
      var src = kids(script, 'Source')[0];
      sections.push({ kind: 'Script', source: (src || script).textContent.trim() });
    }
    var rule = refName(sel, 'RuleRef');
    if (rule) sections.push({ kind: 'Rule', name: rule });
    return sections;
  }

  function condText(c) {
    if (c.group) {
      var j = c.group === 'ANY' ? ' OR ' : ' AND ';
      var inner = c.items.map(condText).join(j);
      return (c.group === 'NONE' ? 'NOT ' : '') + (c.items.length > 1 ? '(' + inner + ')' : inner);
    }
    return (c.app ? c.app + ': ' : '') + c.attr + ' ' + c.op + (c.value ? ' “' + c.value + '”' : '');
  }

  function criteriaSummary(r) {
    var parts = parseSelector(r).map(function (s) {
      if (s.tree) { var t = condText(s.tree); return t.replace(/^\((.*)\)$/, '$1'); }
      if (s.kind === 'Population') return 'member of population “' + s.name + '”';
      if (s.kind === 'Rule') return 'rule “' + s.name + '” returns true';
      return 'custom script returns true';
    });
    var text = parts.join(' AND ');
    return text.length > 180 ? text.substring(0, 177) + '…' : text;
  }

  var GROUP_LABEL = { ALL: 'All of these must be true', ANY: 'At least one of these must be true', NONE: 'None of these may be true' };

  function renderCond(c) {
    if (c.group) {
      return h('div', { class: 'rx-cgroup rx-cgroup-' + c.group.toLowerCase() },
        h('div', { class: 'rx-cgroup-head', text: GROUP_LABEL[c.group] }),
        c.items.length ? c.items.map(renderCond) : h('div', { class: 'rx-empty', text: 'No conditions.' }));
    }
    return h('div', { class: 'rx-cond' },
      c.app ? h('span', { class: 'rx-badge rx-type-ent', text: c.app }) : h('span', { class: 'rx-badge rx-type-other', text: 'Identity' }),
      h('span', { class: 'rx-cond-attr', text: c.attr }),
      c.permission ? h('span', { class: 'rx-muted', text: '(permission)' }) : null,
      h('span', { class: 'rx-cond-op', text: c.op }),
      c.value ? h('span', { class: 'rx-cond-val', text: c.value }) : null,
      c.ignoreCase ? h('span', { class: 'rx-muted', text: 'ignore case' }) : null);
  }

  function renderCriteriaDefinition(r) {
    var sections = parseSelector(r);
    if (!sections.length) return h('p', { class: 'rx-hint', text: 'The criteria could not be shown in readable form. See the raw definition below.' });
    return h('div', { class: 'rx-criteria' },
      sections.length > 1 ? h('p', { class: 'rx-hint', text: 'An identity must meet every block below.' }) : null,
      sections.map(function (s) {
        var body;
        if (s.tree) body = renderCond(s.tree);
        else if (s.kind === 'Population') body = h('div', null,
          h('div', { class: 'rx-cond' }, h('span', { class: 'rx-cond-op', text: 'member of population' }), h('span', { class: 'rx-cond-val', text: s.name || '' })),
          s.filter ? h('pre', { class: 'rx-code', text: s.filter }) : null);
        else if (s.kind === 'Rule') body = h('div', { class: 'rx-cond' }, h('span', { class: 'rx-cond-op', text: 'rule returns true' }), h('span', { class: 'rx-cond-val', text: s.name }));
        else body = h('pre', { class: 'rx-code', text: s.source });
        return h('div', { class: 'rx-csection' },
          h('div', { class: 'rx-csection-head' }, h('b', { text: s.kind }),
            s.apps && s.apps.length ? h('span', { class: 'rx-muted', text: 'Applications: ' + s.apps.join(', ') }) : null),
          body);
      }));
  }

  function renderCriteria(body, r) {
    if (!r.hasSelector) {
      append(body, h('p', { class: 'rx-empty', text: 'This role has no assignment criteria, so nobody gets it automatically.' }));
      return;
    }
    append(body,
      h('h3', { text: 'Who gets this role automatically' }),
      renderCriteriaDefinition(r),
      r.selectorXml ? h('details', { class: 'rx-details' }, h('summary', { text: 'Show the raw XML definition' }), h('pre', { text: r.selectorXml })) : null,
      h('h3', { text: 'Identities that match but are not assigned' }),
      h('div', { class: 'rx-toolbar' },
        h('div', { class: 'rx-muted', text: 'Criteria type: ' + (r.selectorKind || '') }),
        h('button', {
          class: 'rx-btn', disabled: state.candidatesLoading,
          text: state.candidatesLoading ? 'Checking identities…' : (state.candidates ? 'Run again' : 'Find identities that match but are not assigned'),
          onclick: loadCandidates
        })));

    var c = state.candidates;
    if (!c) {
      append(body, h('p', { class: 'rx-hint', text: 'This checks active identities against the role’s assignment criteria and lists the ones that match but do not have the role assigned yet.' }));
      return;
    }

    append(body, h('div', { class: 'rx-summary' },
      h('div', { class: 'rx-sumbox rx-sumbox-warn' }, h('span', { class: 'rx-stat-n', text: String(c.candidateCount) }), h('span', { class: 'rx-stat-l', text: 'match but not assigned' })),
      h('div', { class: 'rx-sumbox' }, h('span', { class: 'rx-stat-n', text: String(c.assignedCount) }), h('span', { class: 'rx-stat-l', text: 'already assigned' })),
      h('div', { class: 'rx-sumbox' }, h('span', { class: 'rx-stat-n', text: String(c.scanned) }), h('span', { class: 'rx-stat-l', text: 'identities checked' })),
      h('div', { class: 'rx-sumbox' }, h('span', { class: 'rx-stat-n', text: (c.elapsedMs / 1000).toFixed(1) + 's' }), h('span', { class: 'rx-stat-l', text: 'run time' }))));

    if (c.truncated) append(body, h('p', { class: 'rx-warn', text: 'Results are partial: the scan stopped at the limits set in the plugin settings (' + c.maxScan + ' identities scanned, ' + c.maxMatches + ' matches).' }));
    if (c.errors) append(body, h('p', { class: 'rx-warn', text: c.errors + ' identities could not be evaluated.' }));
    if (!c.candidates.length) { append(body, h('p', { class: 'rx-empty', text: 'Everyone who matches the criteria already has the role assigned.' })); return; }

    var cf = (state.candFilter || '').toLowerCase();
    var shown = c.candidates.filter(function (i) {
      return !cf || [i.name, i.displayName, i.email, i.department].some(function (v) { return v && String(v).toLowerCase().indexOf(cf) >= 0; });
    });
    append(body,
      h('div', { class: 'rx-toolbar' },
        h('input', {
          class: 'rx-input rx-input-sm', id: 'rx-candsearch', type: 'search', placeholder: 'Search an identity in these results…', value: state.candFilter || '',
          oninput: function (e) {
            state.candFilter = e.target.value; renderMain();
            var el = document.getElementById('rx-candsearch'); if (el) { el.focus(); el.setSelectionRange(el.value.length, el.value.length); }
          }
        }),
        h('span', { class: 'rx-muted', text: cf ? shown.length + ' of ' + c.candidates.length + ' shown' : '' }),
        h('button', {
        class: 'rx-btn rx-btn-ghost', text: 'Export to CSV', onclick: function () {
          csv((r.name + '-unassigned-matches.csv').replace(/\s+/g, '_'), ['Identity', 'Display name', 'Email', 'Department', 'Manager', 'Already has access'],
            shown.map(function (i) { return [i.name, i.displayName, i.email, i.department, i.manager, i.alreadyDetected ? 'Yes' : 'No']; }));
        }
      })),
      h('table', { class: 'rx-table' },
        h('thead', null, h('tr', null, h('th', { text: 'Identity' }), h('th', { text: 'Department' }), h('th', { text: 'Manager' }), h('th', { text: 'Email' }), h('th', { text: 'Already has the access?' }))),
        h('tbody', null, shown.length ? shown.map(function (i) {
          return h('tr', null,
            h('td', null, h('div', { class: 'rx-idname', text: i.displayName }), h('div', { class: 'rx-muted', text: i.name })),
            h('td', { text: i.department || '' }), h('td', { text: i.manager || '' }), h('td', { text: i.email || '' }),
            h('td', null, i.alreadyDetected ? h('span', { class: 'rx-badge rx-src-request', text: 'Yes, detected' }) : h('span', { class: 'rx-badge rx-src-manual', text: 'No' })));
        }) : h('tr', null, h('td', { colspan: '5', class: 'rx-empty', text: 'No identity in these results matches “' + state.candFilter + '”.' })))));
  }

  // ---------------------------------------------------------------- boot

  // Pure helpers, exposed for the automated UI tests.
  window.RoleExplorerTest = { parseSelector: parseSelector, criteriaSummary: criteriaSummary, csvText: csvText, entRows: entRows };

  renderShell();
  renderSidebar();
  renderMain();
  search();
  var initial = readHash();
  if (initial.role) openRole(initial.role, initial.tab, initial.run === '1');
})();
