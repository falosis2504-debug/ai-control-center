// Phase-2 screens: overview (runs/budget/review/verifications), task evidence panel, policy, prices, supply chain, cost certainty.
const { chromium, devices } = require('playwright');
const [base, token, out, p2task] = process.argv.slice(2);
(async () => {
  const b = await chromium.launch(); const errors = [];
  const ctx = async (opts) => { const c = await b.newContext(opts); await c.addInitScript(t => localStorage.setItem('acc.token', t), token);
    const p = await c.newPage(); p.on('pageerror', e => errors.push(String(e))); p.on('console', m => { if (m.type() === 'error') errors.push(m.text()) }); return p }
  const settle = async p => { await p.waitForLoadState('networkidle'); await p.waitForTimeout(400) }
  const p = await ctx({ viewport: { width: 1440, height: 1000 } })
  await p.goto(base + '/overview'); await settle(p); await p.screenshot({ path: out + '/p2-overview.png', fullPage: true })
  await p.goto(base + '/tasks?view=table'); await settle(p); await p.screenshot({ path: out + '/p2-tasks.png' })
  await p.goto(base + '/tasks?all=1'); await settle(p)
  await p.keyboard.press('Control+k'); await p.keyboard.type(p2task); await p.waitForTimeout(700); await p.keyboard.press('Enter'); await settle(p)
  const panel = p.locator('aside.dp .dp-b'); await panel.screenshot({ path: out + '/p2-task-evidence-top.png' })
  await panel.evaluate(el => el.scrollTop = 900); await p.waitForTimeout(200); await panel.screenshot({ path: out + '/p2-task-evidence-mid.png' })
  await panel.evaluate(el => el.scrollTop = 1800); await p.waitForTimeout(200); await panel.screenshot({ path: out + '/p2-task-evidence-bottom.png' })
  for (const [n, path] of [['p2-policy', '/settings?tab=policy'], ['p2-prices', '/settings?tab=prices'], ['p2-supply', '/settings?tab=skills'],
                           ['p2-usage', '/observability?tab=usage'], ['p2-actions', '/actions'], ['p2-audit', '/settings?tab=audit']]) {
    await p.goto(base + path); await settle(p); await p.screenshot({ path: out + '/' + n + '.png' }) }
  const m = await ctx({ ...devices['iPhone 13'] })
  await m.goto(base + '/tasks?all=1'); await settle(m); await m.locator('table.tbl tbody tr').first().click(); await settle(m)
  await m.screenshot({ path: out + '/p2-mobile-task.png' })
  const docW = await m.evaluate(() => document.documentElement.scrollWidth)
  await b.close(); console.log(JSON.stringify({ errors, mobileDocWidth: docW })); process.exit(errors.length ? 1 : 0)
})()
