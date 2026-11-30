// Captures the main screens (desktop dark/light + mobile) and fails on console errors.
// usage: node ui-screens.cjs <baseUrl> <operatorToken> <outDir> [scale]
const { chromium, devices } = require('playwright');
const [base, token, out, scale = '1'] = process.argv.slice(2);

(async () => {
  const browser = await chromium.launch();
  const errors = [];
  async function ctx(opts, theme) {
    const c = await browser.newContext({ ...opts });
    await c.addInitScript(([t, th]) => { localStorage.setItem('acc.token', t); localStorage.setItem('acc.ui.theme', th); }, [token, theme]);
    const p = await c.newPage();
    p.on('console', m => { if (m.type() === 'error') errors.push(m.text()); });
    p.on('pageerror', e => errors.push(String(e)));
    return p;
  }
  const settle = async p => { await p.waitForLoadState('networkidle'); await p.waitForTimeout(400); };
  const desk = { viewport: { width: 1440, height: 900 }, deviceScaleFactor: Number(scale) };

  let p = await ctx(desk, 'dark');
  const shots = [
    ['overview', '/overview'], ['projects', '/projects'], ['project-acc', '/projects/ACC'], ['tasks-table', '/tasks?projectId='],
    ['tasks-kanban', '/tasks?view=kanban'], ['tasks-deps', '/tasks?view=deps'], ['agents', '/agents'], ['workspace', '/workspace'],
    ['workspace-decisions', '/workspace?tab=decisions'], ['actions', '/actions'], ['observability', '/observability'],
    ['usage', '/observability?tab=usage'], ['settings', '/settings'],
  ];
  for (const [name, path] of shots) { await p.goto(base + path); await settle(p); await p.screenshot({ path: `${out}/${name}.png` }); }
  // detail panel: open first task row
  await p.goto(base + '/tasks'); await settle(p);
  await p.locator('table.tbl tbody tr').first().click(); await settle(p);
  await p.screenshot({ path: `${out}/task-panel.png` });
  // session panel
  await p.goto(base + '/agents?tab=history'); await settle(p);
  await p.locator('table.tbl tbody tr').first().click(); await settle(p);
  await p.screenshot({ path: `${out}/session-panel.png` });
  // approval panel from My Actions
  await p.goto(base + '/actions'); await settle(p);
  const ap = p.locator('table.tbl tbody tr').first();
  if (await ap.count()) { await ap.click(); await settle(p); await p.screenshot({ path: `${out}/approval-panel.png` }); }
  // search palette via keyboard
  await p.goto(base + '/overview'); await settle(p);
  await p.keyboard.press('Control+k'); await p.keyboard.type('ACC-5'); await p.waitForTimeout(600);
  await p.screenshot({ path: `${out}/search.png` });
  await p.keyboard.press('Escape');
  // collapsed nav
  await p.keyboard.press('['); await p.waitForTimeout(200); await p.screenshot({ path: `${out}/overview-collapsed.png` });

  p = await ctx(desk, 'light');
  await p.goto(base + '/overview'); await settle(p); await p.screenshot({ path: `${out}/overview-light.png` });
  await p.goto(base + '/tasks?view=kanban'); await settle(p); await p.screenshot({ path: `${out}/kanban-light.png` });

  p = await ctx({ ...devices['iPhone 13'] }, 'dark');
  await p.goto(base + '/overview'); await settle(p); await p.screenshot({ path: `${out}/mobile-overview.png`, fullPage: false });
  await p.locator('button[aria-label="Open navigation"]').click(); await p.waitForTimeout(300);
  await p.screenshot({ path: `${out}/mobile-nav.png` });
  await p.goto(base + '/tasks'); await settle(p);
  await p.locator('table.tbl tbody tr').first().click(); await settle(p);
  await p.screenshot({ path: `${out}/mobile-task-panel.png` });

  // stale state: kill the stream by blocking it and check the indicator
  p = await ctx(desk, 'dark');
  await p.route('**/api/v1/stream**', r => r.abort());
  await p.goto(base + '/overview'); await settle(p); await p.waitForTimeout(2500);
  const liveText = await p.locator('.live').innerText();
  await p.screenshot({ path: `${out}/stale-indicator.png`, clip: { x: 900, y: 0, width: 540, height: 48 } });

  await browser.close();
  console.log(JSON.stringify({ consoleErrors: errors, staleIndicator: liveText }));
  process.exit(errors.length ? 1 : 0);
})();
