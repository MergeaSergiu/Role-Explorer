/*
 * Headless UI tests for Role Explorer. The REST API is replaced by an in-page fake, so no
 * IdentityIQ is needed. Run: node test/ui/ui.test.js   (CHROME_PATH=/path/to/chrome to override)
 */
const path = require('path');
const fs = require('fs');
const puppeteer = require('puppeteer-core');

const CHROME = process.env.CHROME_PATH || ['/usr/bin/google-chrome', '/usr/bin/chromium', '/usr/bin/chromium-browser',
  '/Applications/Google Chrome.app/Contents/MacOS/Google Chrome'].find(p => fs.existsSync(p));
const HARNESS = 'file://' + path.join(__dirname, 'harness.html');

const XSS = '<img src=x onerror="window.__xss=1">"><svg onload="window.__xss=2">';

/** Installed in the page before the app loads; `scenario` is serialised into it. */
function fakeApi(scenario) {
  window.__requests = [];
  window.__xss = undefined;
  const R = (id, name, type, extra) => Object.assign({ id, name, displayName: name, type, disabled: false, hasSelector: false }, extra || {});
  const base = {
    requiredBy: [], permittedBy: [], inheritedBy: [], requires: [], permits: [], inheritsFrom: [], ancestors: [],
    assignedCount: 0, detectedCount: 0, owner: null, description: null
  };
  const roles = scenario.roles.map(r => R(r.id, r.name, r.type));
  window.fetch = function (url) {
    window.__requests.push(url);
    const u = new URL(url, 'http://test');
    const p = decodeURIComponent(u.pathname.replace(/^.*\/roleexplorer\//, ''));
    const q = u.searchParams;
    let status = 200, body;
    if (p === 'search') body = { roles: roles.filter(r => !q.get('q') || r.name.toLowerCase().includes(q.get('q').toLowerCase())), types: ['business', 'it'] };
    else if (/^roles\/[^]+\/identities$/.test(p)) {
      const all = scenario.identities;
      const f = (q.get('q') || '').toLowerCase();
      const rows = all.filter(i => !f || (i.name + i.displayName).toLowerCase().includes(f));
      const start = +q.get('start') || 0;
      body = { kind: q.get('kind'), total: rows.length, start, identities: rows.slice(start, start + (+q.get('limit') || 25)) };
    } else if (/^roles\/[^]+\/entitlements$/.test(p)) {
      const id = p.substring(6, p.length - '/entitlements'.length);
      body = (scenario.entitlements || {})[id] || { role: { id, name: id, type: 'it', entitlements: [] }, contained: [], truncated: false };
    } else if (/^roles\/[^]+\/candidates$/.test(p)) {
      body = { hasSelector: true, selectorKind: 'Attribute match', candidates: scenario.identities, candidateCount: scenario.identities.length,
        assignedCount: 1, scanned: 10, populationSize: 10, truncated: false, errors: 0, elapsedMs: 5, maxScan: 20000, maxMatches: 500 };
    } else if (/^roles\//.test(p)) {
      const id = p.substring(6);
      const d = scenario.details[id];
      if (!d) { status = 404; body = { message: scenario.notFoundMessage || 'Role not found.' }; }
      else body = Object.assign({}, base, R(id, d.name, d.type), d);
    }
    const text = JSON.stringify(body);
    return Promise.resolve({ ok: status < 400, status, statusText: status === 404 ? 'Not Found' : 'OK',
      json: () => Promise.resolve(JSON.parse(text)), text: () => Promise.resolve(text) });
  };
}

const E = (application, attribute, value, extra) => Object.assign({ kind: 'entitlement', application, attribute, value, operation: 'CONTAINS_ALL', any: false, negated: false }, extra || {});
const ENTITLEMENTS = {
  role: { id: 'r1', name: 'Finance Analyst', displayName: 'Finance Analyst', type: 'business', orProfiles: false, entitlements: [] },
  truncated: false,
  contained: [
    { id: 'it1', name: 'IT-SAP-FI-Read', displayName: 'SAP FI read access', type: 'it', relation: 'requires', orProfiles: false,
      entitlements: [E('SAP ERP', 'groups', 'SAP_FI_DISPLAY', { displayName: 'FI display' }), E('SAP ERP', 'groups', 'SAP_CO_DISPLAY')],
      children: [{ id: 'it0', name: 'IT-AD-Base', displayName: 'AD base access', type: 'it', relation: 'inherits', orProfiles: false,
        entitlements: [E('Active Directory', 'memberOf', 'CN=Finance Staff,OU=Groups,DC=corp', { displayName: 'Finance Staff', operation: 'EQ' })], children: [] }] },
    { id: 'it2', name: 'IT-Payments-Approve', displayName: XSS, type: XSS, relation: 'permits', orProfiles: true,
      entitlements: [E(XSS, XSS, XSS, { displayName: XSS }), E('Payments', 'FI_TABLE', 'read,write', { kind: 'permission', operation: 'RIGHTS' })], children: [] }
  ]
};

const SCENARIO = {
  entitlements: { r1: ENTITLEMENTS },
  roles: [{ id: 'r1', name: 'Finance Analyst', type: 'business' }, { id: 'r/2', name: XSS, type: 'it' }],
  identities: [
    { id: 'i1', name: 'alice', displayName: 'Alice ' + XSS, department: XSS, manager: 'M', email: '=HYPERLINK("http://evil")', source: 'Rule', sourceLabel: XSS, assignedOn: 0 },
    { id: 'i2', name: 'bob', displayName: 'Bob Builder', department: 'Finance', manager: 'M', email: 'bob@x', alreadyDetected: true }
  ],
  details: {
    r1: { name: 'Finance Analyst', type: 'business', hasSelector: true, assignedCount: 2, detectedCount: 2, description: XSS, owner: XSS,
      selectorKind: 'Attribute match',
      selectorXml: '<IdentitySelector><MatchExpression and="true">' +
        '<MatchTerm name="department" value="Finance"/>' +
        '<MatchTerm name="title" value="&lt;img src=x onerror=&quot;window.__xss=3&quot;&gt;"/>' +
        '<MatchTerm container="true"><MatchTerm name="location" value="Bucharest"/>' +
        '<MatchTerm name="memberOf" value="CN=FIN"><ApplicationRef><Reference class="sailpoint.object.Application" name="AD"/></ApplicationRef></MatchTerm>' +
        '</MatchTerm></MatchExpression></IdentitySelector>',
      requiredBy: [{ id: 'r/2', name: XSS, displayName: XSS, type: 'it' }],
      ancestors: [{ id: 'r/2', name: XSS, displayName: XSS, type: XSS, relation: 'requires', children: [] }] },
    'r/2': { name: XSS, type: 'it', hasSelector: true, selectorKind: 'Filter',
      requires: [{ id: 'r1', name: 'Finance Analyst', displayName: 'Finance Analyst', type: 'business' }],
      selectorXml: '<!DOCTYPE lolz [<!ENTITY lol "lol"><!ENTITY lol2 "&lol;&lol;&lol;&lol;&lol;&lol;&lol;&lol;">]>' +
        '<IdentitySelector><CompoundFilter><Applications><Reference class="sailpoint.object.Application" name="Workday"/></Applications>' +
        '<CompositeFilter operation="OR"><Filter operation="IN" property="0:status"><Value><List><String>A</String><String>B</String></List></Value></Filter>' +
        '<Filter operation="NOTNULL" property="manager"/><Filter operation="LIKE" matchMode="START" property="title" value="Fin"/></CompositeFilter>' +
        '</CompoundFilter><PopulationRef><Reference class="sailpoint.object.GroupDefinition" name="Pop1"/></PopulationRef>' +
        '<Script><Source>return true;</Source></Script><RuleRef><Reference class="sailpoint.object.Rule" name="My Rule"/></RuleRef></IdentitySelector>',
      populationName: 'Pop1', populationFilter: 'department == "Finance"' }
  }
};

const results = [];
async function test(name, fn) {
  try { await fn(); results.push([true, name]); console.log('  \u2713 ' + name); }
  catch (e) { results.push([false, name]); console.log('  \u2717 ' + name + '\n      ' + (e && e.message)); }
}
function assert(c, m) { if (!c) throw new Error(m || 'assertion failed'); }
const sleep = ms => new Promise(r => setTimeout(r, ms));

(async () => {
  if (!CHROME) { console.error('Chrome not found; set CHROME_PATH'); process.exit(2); }
  const browser = await puppeteer.launch({ executablePath: CHROME, headless: true, args: ['--no-sandbox', '--allow-file-access-from-files'] });
  async function open(hash, scenario) {
    const page = await browser.newPage();
    page.__errors = [];
    page.on('pageerror', e => page.__errors.push(e.message));
    page.on('dialog', d => { page.__errors.push('dialog: ' + d.message()); d.dismiss(); });
    await page.evaluateOnNewDocument(fakeApi, scenario || SCENARIO);
    await page.goto(HARNESS + (hash ? '#' + hash : ''));
    await sleep(300);
    return page;
  }
  const noXss = async page => {
    const flag = await page.evaluate(() => window.__xss);
    assert(flag === undefined, 'script ran from injected markup (window.__xss=' + flag + ')');
    const injected = await page.$$eval('#rx-root img, #rx-root svg', els => els.length);
    assert(injected === 0, injected + ' injected element(s) found in the page');
    assert(page.__errors.length === 0, 'page errors: ' + page.__errors.join('; '));
  };

  console.log('Role Explorer UI tests');

  await test('role list renders hostile role names as text, not HTML', async () => {
    const page = await open('');
    const txt = await page.$eval('.rx-results', el => el.textContent);
    assert(txt.includes('onerror'), 'hostile name should be visible as plain text');
    await noXss(page); await page.close();
  });

  for (const tab of ['contains', 'entitlements', 'identities', 'criteria']) {
    await test('no script injection on the "' + tab + '" tab', async () => {
      const page = await open('role=r1&tab=' + tab);
      if (tab === 'criteria') { await page.click('.rx-btn'); await sleep(200); }
      await noXss(page);
      const head = await page.$eval('.rx-rolehead', el => el.textContent);
      assert(head.includes('<img src=x'), 'description/owner should show literally');
      await page.close();
    });
  }

  await test('role whose name is markup opens and stays inert', async () => {
    const page = await open('role=' + encodeURIComponent('r/2') + '&tab=criteria');
    await noXss(page);
    const h2 = await page.$eval('.rx-rolehead h2', el => el.textContent);
    assert(h2 === XSS, 'title should equal the raw name');
    await page.close();
  });

  await test('role ids are URL-encoded in API calls (no path tricks)', async () => {
    const page = await open('role=' + encodeURIComponent('r/2'));
    const reqs = await page.evaluate(() => window.__requests);
    assert(reqs.some(u => u.endsWith('/roles/r%2F2')), 'expected encoded id in ' + reqs.join(', '));
    await page.close();
  });

  await test('server error messages are shown as text, input is not reflected as HTML', async () => {
    const page = await open('role=nope', Object.assign({}, SCENARIO, { notFoundMessage: XSS }));
    const err = await page.$eval('#rx-error', el => ({ text: el.textContent, shown: getComputedStyle(el).display }));
    assert(err.shown === 'block' && err.text.includes('onerror'), 'error bar should show the message as text: ' + err.text);
    await noXss(page); await page.close();
  });

  await test('assignment criteria: AND / OR groups, application terms, escaped values', async () => {
    const page = await open('role=r1&tab=criteria');
    const groups = await page.$$eval('.rx-cgroup-head', els => els.map(e => e.textContent));
    assert(groups[0] === 'All of these must be true' && groups[1] === 'At least one of these must be true', groups.join('|'));
    const conds = await page.$$eval('.rx-cond', els => els.map(e => e.textContent));
    assert(conds.some(c => c.includes('AD') && c.includes('memberOf') && c.includes('CN=FIN')), conds.join('|'));
    assert(conds.some(c => c.includes('<img src=x')), 'escaped XML value should be visible as text');
    const summary = await page.$eval('.rx-critline', el => el.textContent);
    assert(summary.includes('department is “Finance” AND'), summary);
    await noXss(page); await page.close();
  });

  await test('assignment criteria: filter operators, population, script, rule; DOCTYPE stripped', async () => {
    const page = await open('role=' + encodeURIComponent('r/2') + '&tab=criteria');
    const t = await page.$eval('.rx-criteria', el => el.textContent);
    for (const s of ['Applications: Workday', 'Workday', 'status', 'is one of', 'A, B', 'is not empty', 'starts with',
      'Population', 'Pop1', 'department == "Finance"', 'Script', 'return true;', 'Rule', 'My Rule']) {
      assert(t.includes(s), 'missing "' + s + '"');
    }
    await page.close();
  });

  await test('criteria parser handles broken XML without crashing', async () => {
    const page = await open('');
    const n = await page.evaluate(() => RoleExplorerTest.parseSelector({ selectorXml: '<IdentitySelector><MatchExpression' }).length);
    assert(n === 0, 'expected no sections for broken XML');
    await page.close();
  });

  await test('CSV export neutralises spreadsheet formulas and escapes quotes', async () => {
    const page = await open('');
    const out = await page.evaluate(() => RoleExplorerTest.csvText(['a', 'b'], [
      ['=HYPERLINK("http://evil")', '+1'], ['-2', '@SUM(A1)'], ['ok, "quoted"', 'line\nbreak'], ['\tcmd', null]]));
    const lines = out.split('\r\n');
    assert(lines[1] === '"\'=HYPERLINK(""http://evil"")",\'+1', lines[1]);
    assert(lines[2] === "'-2,'@SUM(A1)", lines[2]);
    assert(lines[3] === '"ok, ""quoted""","line\nbreak"', lines[3]);
    assert(lines[4].startsWith("'\tcmd"), JSON.stringify(lines[4]));
    await page.close();
  });

  await test('role search sends the typed term (debounced) and filters the list', async () => {
    const page = await open('');
    await page.type('.rx-sidebar input[type=search]', 'finance');
    await sleep(500);
    const reqs = await page.evaluate(() => window.__requests.filter(u => u.includes('search?')));
    assert(reqs[reqs.length - 1].includes('q=finance'), reqs.join(', '));
    assert(reqs.length <= 3, 'search should be debounced, got ' + reqs.length + ' calls');
    const items = await page.$$eval('.rx-result', els => els.length);
    assert(items === 1, 'expected 1 role, got ' + items);
    await page.close();
  });

  await test('"Contains" is the first tab and opens by default; there is no "Part of" tab', async () => {
    const page = await open('role=r1');
    const tabs = await page.$$eval('.rx-tab', els => els.map(e => e.textContent));
    assert(tabs.join('|') === 'Contains|Entitlements|Identities|Assignment criteria', tabs.join('|'));
    const active = await page.$eval('.rx-tab-active', el => el.textContent);
    assert(active === 'Contains', 'default tab: ' + active);
    await page.close();
    const old = await open('role=r1&tab=partof');
    const fallback = await old.$eval('.rx-tab-active', el => el.textContent);
    assert(fallback === 'Contains', 'old Part of links should open Contains, got ' + fallback);
    await old.close();
  });

  await test('identities tab shows no department or manager columns', async () => {
    for (const kind of ['assigned', 'detected']) {
      const page = await open('role=r1&tab=identities');
      if (kind === 'detected') { await page.click('.rx-segbtn:nth-child(2)'); await sleep(200); }
      const heads = await page.$$eval('.rx-tabbody thead th', els => els.map(e => e.textContent));
      assert(heads.length && !heads.includes('Department') && !heads.includes('Manager'), kind + ': ' + heads.join('|'));
      const cells = await page.$$eval('.rx-tabbody tbody tr:last-child td', els => els.map(e => e.textContent));
      assert(cells.length === heads.length && !cells.includes('Finance'), kind + ' row: ' + cells.join('|'));
      await page.close();
    }
  });

  await test('identity search inside a role filters the list', async () => {
    const page = await open('role=r1&tab=identities');
    await page.type('#rx-idsearch', 'bob');
    await sleep(600);
    const rows = await page.$$eval('.rx-tabbody tbody tr', els => els.map(e => e.textContent));
    assert(rows.length === 1 && rows[0].includes('Bob Builder'), rows.join('|'));
    const focused = await page.evaluate(() => document.activeElement && document.activeElement.id);
    assert(focused === 'rx-idsearch', 'focus should stay in the search box');
    await page.close();
  });

  await test('search inside criteria matches filters results on the page', async () => {
    const page = await open('role=r1&tab=criteria');
    await page.click('.rx-btn'); await sleep(200);
    await page.type('#rx-candsearch', 'bob'); await sleep(100);
    const rows = await page.$$eval('.rx-tabbody tbody tr', els => els.map(e => e.textContent));
    assert(rows.length === 1 && rows[0].includes('Bob'), rows.join('|'));
    await page.close();
  });

  await test('entitlements tab lists each directly connected role with its entitlements and the roles below it', async () => {
    const page = await open('role=r1&tab=entitlements');
    const reqs = await page.evaluate(() => window.__requests);
    assert(reqs.some(u => u.endsWith('/roles/r1/entitlements')), reqs.join(', '));
    const cards = await page.$$eval('.rx-tabbody .rx-entlist > .rx-entrole > summary', els => els.map(e => e.textContent));
    assert(cards.length === 2, 'expected 2 direct roles, got ' + cards.length);
    assert(cards[0].includes('Requires') && cards[0].includes('SAP FI read access') && cards[0].includes('2 entitlements'), cards[0]);
    assert(cards[1].includes('Permits'), cards[1]);
    const nested = await page.$eval('.rx-entrole-nested', el => el.textContent);
    assert(nested.includes('Inherits from') && nested.includes('AD base access') && nested.includes('Finance Staff') &&
      nested.includes('CN=Finance Staff,OU=Groups,DC=corp'), nested);
    assert(nested.includes('Path: Finance Analyst › SAP FI read access › AD base access'), nested);
    const sums = await page.$$eval('.rx-sumbox .rx-stat-n', els => els.map(e => e.textContent));
    assert(sums.join(',') === '3,2,4,3', 'granted, requestable, apps, roles: ' + sums.join(','));
    const own = await page.$eval('.rx-tabbody', el => el.textContent);
    assert(own.includes('This role has no entitlement profiles of its own.'), 'own section');
    assert(own.includes('Permission on FI_TABLE') && own.includes('any one of its profiles'), 'permission row and OR-profile hint');
    await noXss(page); await page.close();
  });

  await test('entitlement search filters rows and hides roles without a match', async () => {
    const page = await open('role=r1&tab=entitlements');
    await page.type('#rx-entsearch', 'finance staff'); await sleep(100);
    const rows = await page.$$eval('.rx-enttable tbody tr', els => els.map(e => e.textContent));
    assert(rows.length === 1 && rows[0].includes('Finance Staff'), rows.join('|'));
    const cards = await page.$$eval('.rx-entlist > .rx-entrole', els => els.length);
    assert(cards === 1, 'only the role path leading to the match should stay, got ' + cards);
    const focused = await page.evaluate(() => document.activeElement && document.activeElement.id);
    assert(focused === 'rx-entsearch', 'focus should stay in the search box');
    await page.close();
  });

  await test('entitlements are loaded once per role and the request id is URL-encoded', async () => {
    const page = await open('role=' + encodeURIComponent('r/2') + '&tab=contains');
    await page.click('.rx-toolbar-end .rx-btn'); await sleep(200);
    await page.click('.rx-tab:nth-child(1)'); await sleep(50);
    await page.click('.rx-tab:nth-child(2)'); await sleep(200);
    const reqs = await page.evaluate(() => window.__requests.filter(u => u.includes('/entitlements')));
    assert(reqs.length === 1 && reqs[0].endsWith('/roles/r%2F2/entitlements'), reqs.join(', '));
    await page.close();
  });

  await browser.close();
  const failed = results.filter(r => !r[0]).length;
  console.log('\n' + (results.length - failed) + ' passed, ' + failed + ' failed');
  process.exit(failed ? 1 : 0);
})().catch(e => { console.error(e); process.exit(1); });
