/**
 * Local screenshots of the AutoSpotting Groups dashboard and Analytics tab on seeded data.
 * Not part of the production build. Needs the `playwright` package (not a dependency of this app):
 *   PLAYWRIGHT_DIR=/path/with/node_modules/playwright  [CHROME_PATH=/path/to/chrome]  node scripts/as-screens.mjs
 * Starts `vite` on port 5199, answers every /api request from src/demo/autospottingScreenFixtures.ts
 * (no backend, no cloud) and writes PNGs to SCREENS_DIR (default ./as-screens, outside git in practice).
 */
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import path from 'node:path';

const PORT = 5199;
const BASE = `http://localhost:${PORT}`;
const OUT = process.env.SCREENS_DIR || path.resolve('as-screens');
const require = createRequire(path.join(process.env.PLAYWRIGHT_DIR || process.cwd(), 'noop.js'));
const { chromium } = require('playwright');
mkdirSync(OUT, { recursive: true });

const vite = spawn('npx', ['vite', '--port', String(PORT), '--strictPort'], { stdio: 'ignore' });
const stop = () => vite.kill('SIGTERM');
process.on('exit', stop);

async function waitForServer() {
  for (let i = 0; i < 120; i++) {
    try {
      if ((await fetch(`${BASE}/`)).ok) return;
    } catch {
      /* not up yet */
    }
    await new Promise(r => setTimeout(r, 500));
  }
  throw new Error('vite did not start');
}

const failures = [];
const check = (ok, msg) => {
  console.log(`${ok ? 'PASS' : 'FAIL'} ${msg}`);
  if (!ok) failures.push(msg);
};

async function run(browser, kind) {
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 3000 }, timezoneId: 'Asia/Kolkata' });
  // A page on the dev origin that loads the fixtures module; the route handler asks it for answers.
  const helper = await ctx.newPage();
  await helper.goto(`${BASE}/__helper`);
  await helper.evaluate(() => import('/src/demo/autospottingScreenFixtures.ts').then(m => { window.fx = m; }));
  await ctx.route(u => u.pathname.startsWith('/api/'), async route => {
    const url = new URL(route.request().url());
    const v2 = url.pathname.indexOf('/api/autospotting/v2');
    const json = body => route.fulfill({ status: 200, contentType: 'application/json', body: JSON.stringify(body) });
    if (v2 >= 0) {
      const rest = url.pathname.slice(v2 + '/api/autospotting/v2'.length) + url.search;
      const ans = await helper.evaluate(([k, p]) => window.fx.answerV2(k, p), [kind, rest]);
      return route.fulfill({ status: ans.status, contentType: 'application/json', body: JSON.stringify(ans.body) });
    }
    if (/\/user\/profile|\/billops\/profile/.test(url.pathname)) {
      return json({ email: 'fixture@example.com', name: 'Fixture', roles: ['ROLE_XAMOPS'], authorities: ['ROLE_XAMOPS'] });
    }
    if (/account-manager\/accounts/.test(url.pathname)) return json(await helper.evaluate(() => window.fx.fixtureAccounts));
    if (/client-intake\/has-submitted/.test(url.pathname)) return json({ submitted: true });
    return json({});
  });
  const page = await ctx.newPage();
  page.on('pageerror', e => console.log(`[${kind}] pageerror: ${e.message}`));
  await page.goto(`${BASE}/autospotting`);
  page.on('console', m => m.type() === 'error' && console.log(`[${kind}] console: ${m.text().slice(0, 200)}`));
  await page.getByRole('region', { name: 'Running instances' }).waitFor({ timeout: 30000 }).catch(async e => {
    await page.screenshot({ path: `${OUT}/${kind}-debug.png` });
    throw e;
  });
  await page.waitForSelector('[data-testid="chart-point"], [role="status"]', { timeout: 30000 });
  await page.waitForTimeout(800);

  // Groups: strip collapsed, chart, strip expanded.
  await page.screenshot({ path: `${OUT}/${kind}-groups-collapsed.png`, fullPage: true });
  const chart = page.getByRole('region', { name: 'Running instances' });
  const paths = await chart.locator('svg path').evaluateAll(ps =>
    ps.map(p => {
      const b = p.getBBox();
      return { w: b.width, h: b.height, d: (p.getAttribute('d') || '').length };
    }),
  );
  const drawn = paths.filter(p => p.w > 100 && p.d > 20);
  check(drawn.length >= 2, `${kind}: Running instances chart has at least two drawn lines (widths ${paths.map(p => Math.round(p.w)).join(',')})`);
  const details = page.getByRole('button', { name: /details/i }).first();
  if (await details.count()) {
    await details.click();
    await page.waitForTimeout(300);
  }
  await page.screenshot({ path: `${OUT}/${kind}-groups-expanded.png`, fullPage: true });

  // Analytics.
  await page.getByRole('tab', { name: /^Analytics/ }).or(page.getByRole('button', { name: /^Analytics/ })).first().click();
  await page.getByRole('tab', { name: 'Overview' }).waitFor({ timeout: 30000 });
  await page.waitForTimeout(1200);
  await page.screenshot({ path: `${OUT}/${kind}-analytics-overview.png`, fullPage: true });
  // F12: a heatmap cell opens its events.
  const cell = page.getByRole('table', { name: 'Interruptions by instance type and zone' }).getByRole('button').first();
  if (await cell.count()) {
    await cell.click();
    const opened = await page.getByRole('region', { name: 'Cell events' }).isVisible();
    check(opened, `${kind}: clicking a heatmap cell opens its events`);
    await page.getByRole('region', { name: 'Cell events' }).screenshot({ path: `${OUT}/${kind}-heatmap-drilldown.png` }).catch(() => undefined);
    await page.screenshot({ path: `${OUT}/${kind}-heatmap-drilldown-page.png`, fullPage: true });
  }
  await page.getByRole('tab', { name: /^Events/ }).click();
  await page.getByText(/Showing 1 to/).waitFor({ timeout: 30000 });
  await page.screenshot({ path: `${OUT}/${kind}-events-page1.png`, fullPage: true });
  // F12: an event row opens its details.
  const first = page.getByRole('button', { name: /^Details of / }).first();
  if (await first.count()) {
    await first.click();
    check(await page.getByRole('region', { name: 'Event details' }).isVisible(), `${kind}: clicking an event opens its details`);
    await page.screenshot({ path: `${OUT}/${kind}-events-drilldown.png`, fullPage: true });
    await first.click();
  }
  const next = page.getByRole('button', { name: /next/i });
  if (await next.isEnabled().catch(() => false)) {
    await next.click();
    await page.getByText(/Showing 26 to/).waitFor({ timeout: 30000 });
    await page.screenshot({ path: `${OUT}/${kind}-events-page2.png`, fullPage: true });
  } else {
    check(kind === 'little', `${kind}: Next is enabled with more than one page`);
  }
  // F10: Activity shows one row per operation; expand the first one.
  await page.getByRole('tab', { name: /^Activity/ }).or(page.getByRole('button', { name: /^Activity/ })).first().click();
  const steps = page.getByRole('button', { name: /^\d+ steps$/ }).first();
  await steps.waitFor({ timeout: 30000 });
  await steps.click();
  check((await page.getByTestId('activity-step').count()) >= 2, `${kind}: an Activity operation expands to its steps`);
  await page.waitForTimeout(500);
  if ((await page.getByTestId('activity-step').count()) === 0) await steps.click();
  await page.getByTestId('activity-step').first().waitFor({ timeout: 10000 });
  await page.getByRole('region', { name: 'Activity' }).screenshot({ path: `${OUT}/${kind}-activity-expanded.png` });
  await ctx.close();
}

try {
  await waitForServer();
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH || undefined });
  for (const kind of ['little', 'lots']) await run(browser, kind);
  await browser.close();
} finally {
  stop();
}
if (failures.length) process.exit(1);
