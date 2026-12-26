/**
 * Local screenshots of every AutoSpotting tab and the group drawer on seeded data, at 1280 and 1440 px, with a
 * little-data and a lots-of-data fixture. Not part of the production build. Needs the `playwright` package (not a
 * dependency of this app):
 *   PLAYWRIGHT_DIR=/path/with/node_modules/playwright  [CHROME_PATH=/path/to/chrome]  node scripts/as-screens.mjs
 * Starts `vite` on port 5199, answers every /api request from src/demo/autospottingScreenFixtures.ts
 * (no backend, no cloud) and writes PNGs to SCREENS_DIR (default ./as-screens, outside git in practice).
 * Every shot also asserts: no page error, and no horizontal overflow of the page.
 */
import { spawn } from 'node:child_process';
import { createRequire } from 'node:module';
import { mkdirSync } from 'node:fs';
import path from 'node:path';

const PORT = 5199;
const BASE = `http://localhost:${PORT}`;
const OUT = process.env.SCREENS_DIR || path.resolve('as-screens');
const WIDTHS = (process.env.WIDTHS || '1280,1440').split(',').map(Number);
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

/** A browser context whose /api calls are answered from the fixtures (`scenario`: an AutoSpotting-only panel scenario, or none). */
async function openContext(browser, kind, width, scenario) {
  const ctx = await browser.newContext({ viewport: { width, height: 900 }, timezoneId: 'Asia/Kolkata' });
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
      const ans = await helper.evaluate(([k, p, s]) => window.fx.answerV2(k, p, s), [kind, rest, scenario]);
      return route.fulfill({ status: ans.status, contentType: 'application/json', body: JSON.stringify(ans.body) });
    }
    if (/\/user\/profile|\/billops\/profile/.test(url.pathname)) {
      return json({ email: 'fixture@example.com', name: 'Fixture', roles: ['ROLE_XAMOPS'], authorities: ['ROLE_XAMOPS'] });
    }
    if (/account-manager\/accounts/.test(url.pathname)) return json(await helper.evaluate(() => window.fx.fixtureAccounts));
    if (/client-intake\/has-submitted/.test(url.pathname)) return json({ submitted: true });
    return json({});
  });
  return ctx;
}
async function run(browser, kind, width) {
  const tag = `${kind}-${width}`;
  const errors = [];
  const ctx = await openContext(browser, kind, width);
  const drawerGroups = await ctx.pages()[0].evaluate(k => window.fx.DRAWER_GROUPS[k], kind);
  const page = await ctx.newPage();
  page.on('pageerror', e => {
    errors.push(e.message);
    console.log(`[${tag}] pageerror: ${e.message}`);
  });

  const shot = async name => {
    await page.waitForTimeout(700);
    const file = `${OUT}/${tag}-${name}.png`;
    // The app shell scrolls inside a container, so fullPage alone stays one viewport tall. Grow the viewport by the
    // largest hidden scroll height (not for the drawer, which scrolls on its own), shoot, then restore it.
    const extra = name.startsWith('drawer')
      ? 0
      : await page.evaluate(() =>
          Math.max(0, ...[...document.querySelectorAll('*')].filter(e => /(auto|scroll)/.test(getComputedStyle(e).overflowY) && e.scrollHeight > e.clientHeight + 1 && e.clientHeight > 300).map(e => e.scrollHeight - e.clientHeight)));
    if (extra > 0) {
      await page.setViewportSize({ width, height: 900 + extra });
      await page.waitForTimeout(400);
    }
    await page.screenshot({ path: file, fullPage: true });
    if (extra > 0) await page.setViewportSize({ width, height: 900 });
    // The page itself must not scroll sideways: wide tables scroll inside their own card.
    const overflow = await page.evaluate(() => {
      const main = document.querySelector('[data-testid="as-page"]');
      const box = main ? main.getBoundingClientRect() : null;
      return { doc: document.documentElement.scrollWidth - window.innerWidth, main: main ? main.scrollWidth - main.clientWidth : 0, w: box ? box.width : 0 };
    });
    check(overflow.doc <= 1 && overflow.main <= 1, `${tag}: ${name} has no horizontal overflow (page +${overflow.doc}px, content +${overflow.main}px)`);
  };
  const open = async (view, extra = '') => {
    await page.goto(`${BASE}/autospotting?view=${view}${extra}`);
    await page.getByTestId('as-page').waitFor({ timeout: 30000 });
  };

  // Overview.
  await open('overview');
  await page.getByTestId('kpi-row').waitFor({ timeout: 30000 });
  await page.getByTestId('daily-cost').waitFor({ timeout: 30000 });
  await shot('overview');
  // Groups.
  await open('groups');
  await page.getByRole('table').first().waitFor({ timeout: 30000 });
  await shot('groups');
  // Insights, and its Events sub-tab.
  await open('insights');
  await page.getByTestId('insights-kpis').waitFor({ timeout: 30000 });
  await shot('insights');
  await page.getByRole('tab', { name: /^Events/ }).click();
  await page.getByText(/Showing 1 to/).waitFor({ timeout: 30000 });
  await shot('insights-events');
  // Activity.
  await open('activity');
  await page.getByRole('table').first().waitFor({ timeout: 30000 });
  await shot('activity');
  // Commitments.
  await open('commitments');
  await page.getByText('Protect my commitments').waitFor({ timeout: 30000 });
  await shot('commitments');
  // The drawer: a managed group on each tab.
  await open('groups', `&group=${drawerGroups.managed}`);
  const drawer = page.getByRole('dialog');
  await drawer.waitFor({ timeout: 30000 });
  await page.getByTestId('drawer-overview').waitFor({ timeout: 30000 });
  await shot('drawer-overview');
  for (const [tabName, file] of [['Instances', 'drawer-instances'], ['Settings', 'drawer-settings'], ['Timeline', 'drawer-timeline'], ['Savings', 'drawer-savings']]) {
    await drawer.getByRole('tab', { name: tabName }).click();
    await shot(file);
  }
  // A paused group (Re-apply / Keep) and an ineligible group (the fix for each reason).
  if (drawerGroups.paused) {
    await open('groups', `&group=${drawerGroups.paused}`);
    await page.getByTestId('drawer-overview').waitFor({ timeout: 30000 });
    check((await page.getByRole('button', { name: 'Re-apply XamOps settings' }).count()) === 1, `${tag}: a paused group offers Re-apply XamOps settings`);
    await shot('drawer-paused');
  }
  if (drawerGroups.ineligible) {
    await open('groups', `&group=${drawerGroups.ineligible}`);
    await page.getByTestId('fix-list').waitFor({ timeout: 30000 });
    check((await page.getByTestId('fix-item').count()) >= 2, `${tag}: an ineligible group lists the fix for each reason`);
    await shot('drawer-ineligible');
  }
  // The Glossary.
  await open('overview');
  await page.getByRole('button', { name: 'Glossary' }).click();
  await shot('glossary');
  check(errors.length === 0, `${tag}: no page errors (${errors.length})`);
  await ctx.close();
}

const AS_SCENARIOS = [
  'as-not-connected', 'as-link-issued', 'as-setting-up', 'as-probing', 'as-connected', 'as-permissions-missing', 'as-link-expired',
  'as-role-missing', 'as-stack-unreadable', 'as-cannot-manage', 'as-events-off', 'as-update', 'as-disconnect',
];
const AS_WIDTH = Number(process.env.AS_WIDTH || 1440);
/** The read-only setup path and every status panel of the AutoSpotting-only connection, in the page's current layout. */
async function runAsOnly(browser, scenario) {
  const ctx = await openContext(browser, 'little', AS_WIDTH, scenario);
  const page = await ctx.newPage();
  const errors = [];
  page.on('pageerror', e => {
    errors.push(e.message);
    console.log(`[${scenario}] pageerror: ${e.message}`);
  });
  await page.addInitScript(() => { window.__opened = []; window.open = (...a) => { window.__opened.push(a); return null; }; });
  const snap = async name => {
    await page.waitForTimeout(700);
    const extra = await page.evaluate(() =>
      Math.max(0, ...[...document.querySelectorAll('*')].filter(e => /(auto|scroll)/.test(getComputedStyle(e).overflowY) && e.scrollHeight > e.clientHeight + 1 && e.clientHeight > 300).map(e => e.scrollHeight - e.clientHeight)));
    if (extra > 0) {
      await page.setViewportSize({ width: AS_WIDTH, height: 900 + extra });
      await page.waitForTimeout(400);
    }
    await page.screenshot({ path: `${OUT}/${name}.png`, fullPage: true });
    if (extra > 0) await page.setViewportSize({ width: AS_WIDTH, height: 900 });
  };
  await page.goto(`${BASE}/autospotting`);
  const expectPanel = ['as-connected', 'as-disconnect', 'as-update'].includes(scenario) ? null : page.getByRole('region', { name: 'Enable AutoSpotting only' });
  if (expectPanel) await expectPanel.waitFor({ timeout: 30000 });
  else await page.getByTestId('as-connection-status').waitFor({ timeout: 30000 });
  await page.waitForTimeout(800);
  if (scenario === 'as-not-connected') {
    // The setup path: the first screen, then the link is issued and the AWS page is opened in a new tab.
    check((await page.getByTestId('kpi-row').count()) === 0, `${scenario}: Overview shows no KPI row for a read-only account`);
    check((await page.getByText(/Saved this month|Saves per month|Daily cost/).count()) === 0, `${scenario}: Overview shows no savings figure or cost chart`);
    await snap('as-only-setup-1-start');
    await page.getByRole('button', { name: 'Open AWS CloudFormation' }).click();
    await page.getByRole('link', { name: 'Open the link' }).waitFor({ timeout: 10000 });
    const opened = await page.evaluate(() => window.__opened);
    check(opened.length === 1 && opened[0][1] === '_blank' && opened[0][2] === 'noopener,noreferrer', `${scenario}: the AWS link opens in a new tab with noopener`);
    await snap('as-only-setup-2-link-opened');
    await page.goto(`${BASE}/autospotting?view=groups`);
    await page.getByText(/Preview\. Enable AutoSpotting only to change these/).waitFor({ timeout: 30000 });
    check((await page.getByText(/connected read-only/).count()) === 0, `${scenario}: no read-only wording in the rows`);
    check((await page.getByText(/Could save/).count()) === 0, `${scenario}: no savings figure in the preview rows`);
    check((await page.getByText('Kubernetes node groups are managed by nk8.').count()) === 1, `${scenario}: a group that cannot be managed shows its own reason`);
    await snap('as-only-groups-preview');
    await page.goto(`${BASE}/autospotting`);
    await expectPanel.waitFor({ timeout: 30000 });
  }
  if (scenario === 'as-disconnect') {
    await page.getByRole('button', { name: 'AutoSpotting menu' }).click();
    await page.getByRole('menuitem', { name: 'Disconnect AutoSpotting' }).click();
    await page.getByRole('dialog').waitFor({ timeout: 10000 });
    await page.waitForTimeout(300);
  }
  if (scenario === 'as-update') {
    check(await page.getByRole('status', { name: 'Update stack' }).getByText(/The XamOps AutoSpotting stack/).isVisible(), `${scenario}: the banner names the AutoSpotting stack`);
  }
  await snap(scenario);
  if (expectPanel) await expectPanel.screenshot({ path: `${OUT}/${scenario}-panel.png` });
  if (scenario === 'as-connected') await page.getByTestId('as-connection-status').screenshot({ path: `${OUT}/${scenario}-panel.png` });
  if (scenario === 'as-update') await page.getByRole('status', { name: 'Update stack' }).screenshot({ path: `${OUT}/${scenario}-panel.png` });
  check(errors.length === 0, `${scenario}: no page errors (${errors.length})`);
  await ctx.close();
}
try {
  await waitForServer();
  const browser = await chromium.launch({ executablePath: process.env.CHROME_PATH || undefined });
  if (process.env.AS_ONLY !== '1') for (const kind of ['little', 'lots']) for (const w of WIDTHS) await run(browser, kind, w);
  for (const scenario of AS_SCENARIOS) await runAsOnly(browser, scenario);
  await browser.close();
} finally {
  stop();
}
if (failures.length) process.exit(1);
