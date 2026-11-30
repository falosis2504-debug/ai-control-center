// axe-core WCAG 2.1 AA scan of every view (dark + light) + keyboard checks.
// usage: node a11y-scan.cjs <base> <token> <path/to/axe.min.js>
const { chromium } = require('playwright');
const fs = require('fs');
const [base, token, axePath] = process.argv.slice(2);
const axeSrc = fs.readFileSync(axePath, 'utf8');
const views = ['/overview', '/projects', '/projects/ACC', '/tasks', '/tasks?view=kanban', '/tasks?view=deps', '/agents', '/agents?tab=agents',
  '/workspace', '/workspace?tab=decisions', '/actions', '/observability', '/observability?tab=usage', '/settings', '/settings?tab=tokens'];
(async () => {
  const b = await chromium.launch();
  const report = { violations: {}, keyboard: {} };
  for (const theme of ['dark', 'light']) {
    const c = await b.newContext({ viewport: { width: 1440, height: 900 } });
    await c.addInitScript(([t, th]) => { localStorage.setItem('acc.token', t); localStorage.setItem('acc.ui.theme', th); }, [token, theme]);
    const p = await c.newPage();
    for (const v of views) {
      await p.goto(base + v); await p.waitForLoadState('networkidle'); await p.waitForTimeout(300);
      await p.addScriptTag({ content: axeSrc });
      const r = await p.evaluate(async () => (await axe.run(document, { runOnly: { type: 'tag', values: ['wcag2a', 'wcag2aa', 'wcag21a', 'wcag21aa'] } })).violations
        .map(v => ({ id: v.id, impact: v.impact, n: v.nodes.length, sample: v.nodes[0]?.target.join(' '), msg: v.nodes[0]?.failureSummary?.split('\n')[1] })));
      for (const x of r) { const k = theme + ' ' + x.id; (report.violations[k] ??= { impact: x.impact, pages: [], sample: x.sample, msg: x.msg }).pages.push(v + ' (' + x.n + ')'); }
    }
    if (theme === 'dark') {
      // keyboard: Tab reaches a task row, Enter opens panel, Esc closes; Ctrl+K opens dialog with focus in input
      await p.goto(base + '/tasks'); await p.waitForLoadState('networkidle');
      let found = false;
      for (let i = 0; i < 40 && !found; i++) { await p.keyboard.press('Tab'); found = await p.evaluate(() => document.activeElement?.tagName === 'TR'); }
      report.keyboard.tabReachesRow = found;
      await p.keyboard.press('j'); report.keyboard.jMovesFocus = await p.evaluate(() => document.activeElement?.tagName === 'TR');
      await p.keyboard.press('Enter'); await p.waitForTimeout(400);
      report.keyboard.enterOpensPanel = await p.locator('aside.dp').isVisible();
      await p.keyboard.press('Escape'); await p.waitForTimeout(200);
      report.keyboard.escClosesPanel = !(await p.locator('aside.dp').count());
      await p.keyboard.press('Control+k'); await p.waitForTimeout(200);
      report.keyboard.ctrlKFocusesSearch = await p.evaluate(() => document.activeElement?.classList.contains('pal-in'));
      await p.keyboard.press('Escape');
      await p.keyboard.press('g'); await p.keyboard.press('m'); await p.waitForTimeout(400);
      report.keyboard.gmNavigates = p.url().endsWith('/actions');
      report.keyboard.focusRingVisible = await p.evaluate(() => { const r = document.querySelector('.snb-i'); r.focus(); return getComputedStyle(r).outlineStyle !== 'none'; });
    }
    await c.close();
  }
  // mobile touch targets
  const m = await b.newContext({ viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true });
  await m.addInitScript(t => localStorage.setItem('acc.token', t), token);
  const mp = await m.newPage(); await mp.goto(base + '/overview'); await mp.waitForLoadState('networkidle');
  report.smallTouchTargets = await mp.evaluate(() => [...document.querySelectorAll('button, a, input, select')].filter(e => e.offsetParent)
    .map(e => { const r = e.getBoundingClientRect(); return { el: (e.getAttribute('aria-label') || e.textContent || e.tagName).trim().slice(0, 24), w: Math.round(r.width), h: Math.round(r.height) }; })
    .filter(x => x.h < 32 || x.w < 32).slice(0, 15));
  await b.close();
  console.log(JSON.stringify(report, null, 1));
})();
