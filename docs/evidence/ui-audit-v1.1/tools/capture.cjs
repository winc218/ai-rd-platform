/* UI 全量视觉审计截图 + 样式度量（Playwright-core + 本机 Edge）
 * 产出：ai-rd-platform/docs/evidence/ui-audit-v1.1/*.png + tools/ui-audit/metrics.json
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const BASE = 'http://127.0.0.1:8080';
const OUT = path.resolve(__dirname, '..');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';

fs.mkdirSync(OUT, { recursive: true });

const METRICS_JS = () => {
  const vis = (el) => {
    const r = el.getBoundingClientRect();
    const s = getComputedStyle(el);
    return r.width > 0 && r.height > 0 && s.visibility !== 'hidden' && s.display !== 'none' && s.opacity !== '0';
  };
  const parse = (c) => {
    const m = String(c).match(/rgba?\(([\d.]+),\s*([\d.]+),\s*([\d.]+)(?:,\s*([\d.]+))?\)/);
    if (!m) return null;
    return { r: +m[1], g: +m[2], b: +m[3], a: m[4] === undefined ? 1 : +m[4] };
  };
  const lum = ({ r, g, b }) => {
    const f = (v) => { v /= 255; return v <= 0.03928 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4); };
    return 0.2126 * f(r) + 0.7152 * f(g) + 0.0722 * f(b);
  };
  const ratio = (fg, bg) => {
    const l1 = lum(fg), l2 = lum(bg);
    return (Math.max(l1, l2) + 0.05) / (Math.min(l1, l2) + 0.05);
  };
  const effBg = (el) => {
    let n = el;
    while (n && n !== document.documentElement) {
      const s = getComputedStyle(n);
      if (s.backgroundImage && s.backgroundImage !== 'none') return { unknown: true };
      const c = parse(s.backgroundColor);
      if (c && c.a > 0.6) return c;
      n = n.parentElement;
    }
    return { r: 255, g: 255, b: 255, a: 1 };
  };

  const census = { fontSize: {}, color: {}, bg: {}, radius: {}, shadow: {}, fontWeight: {}, lineHeight: {} };
  const inc = (m, k) => { if (k === undefined || k === null || k === '') return; m[k] = (m[k] || 0) + 1; };
  const contrastIssues = [];
  const all = Array.from(document.body.querySelectorAll('*'));

  for (const el of all) {
    if (!vis(el)) continue;
    const s = getComputedStyle(el);
    inc(census.fontSize, s.fontSize);
    inc(census.color, s.color);
    inc(census.fontWeight, s.fontWeight);
    inc(census.lineHeight, s.lineHeight);
    inc(census.radius, s.borderRadius);
    if (s.boxShadow && s.boxShadow !== 'none') inc(census.shadow, s.boxShadow);
    if (s.backgroundColor && s.backgroundColor !== 'rgba(0, 0, 0, 0)') inc(census.bg, s.backgroundColor);

    const directText = Array.from(el.childNodes).filter((n) => n.nodeType === 3).map((n) => n.textContent.trim()).join('').trim();
    if (!directText) continue;
    if (el.closest('.ant-table-measure-row')) continue;
    const fg = parse(s.color);
    if (!fg) continue;
    const bg = effBg(el);
    if (bg.unknown) continue;
    const r = ratio(fg, bg);
    const fontSize = parseFloat(s.fontSize);
    const bold = parseInt(s.fontWeight, 10) >= 700;
    const large = fontSize >= 24 || (fontSize >= 18.66 && bold);
    const need = large ? 3 : 4.5;
    if (r < need) {
      contrastIssues.push({
        text: directText.slice(0, 40),
        ratio: Math.round(r * 100) / 100,
        need,
        color: s.color,
        bg: `rgb(${bg.r},${bg.g},${bg.b})`,
        fontSize: s.fontSize,
        fontWeight: s.fontWeight,
        tag: el.tagName.toLowerCase(),
        cls: String(el.className).slice(0, 80),
      });
    }
  }

  const box = (sel) => {
    const el = document.querySelector(sel);
    if (!el) return null;
    const s = getComputedStyle(el);
    const r = el.getBoundingClientRect();
    return {
      h: Math.round(r.height), w: Math.round(r.width),
      font: s.fontSize, weight: s.fontWeight, color: s.color, bg: s.backgroundColor,
      pad: s.padding, radius: s.borderRadius, shadow: s.boxShadow,
    };
  };

  const th = document.querySelector('.ant-table-thead th');
  const td = document.querySelector('.ant-table-tbody td');
  return {
    title: document.title,
    url: location.pathname + location.search,
    viewport: { w: innerWidth, h: innerHeight },
    doc: { scrollW: document.documentElement.scrollWidth, scrollH: document.documentElement.scrollHeight },
    horizontalOverflow: document.documentElement.scrollWidth - innerWidth,
    census: {
      fontSize: Object.entries(census.fontSize).sort((a, b) => b[1] - a[1]).slice(0, 12),
      color: Object.entries(census.color).sort((a, b) => b[1] - a[1]).slice(0, 12),
      bg: Object.entries(census.bg).sort((a, b) => b[1] - a[1]).slice(0, 12),
      radius: Object.entries(census.radius).sort((a, b) => b[1] - a[1]).slice(0, 10),
      shadow: Object.entries(census.shadow).sort((a, b) => b[1] - a[1]).slice(0, 10),
      fontWeight: Object.entries(census.fontWeight).sort((a, b) => b[1] - a[1]).slice(0, 8),
    },
    components: {
      layoutHeader: box('.layout-header'),
      pageCard: box('.page-card'),
      tableHead: th ? { ...box('.ant-table-thead th'), font: getComputedStyle(th).fontSize, pad: getComputedStyle(th).padding } : null,
      tableCell: td ? { ...box('.ant-table-tbody td'), font: getComputedStyle(td).fontSize, pad: getComputedStyle(td).padding } : null,
      button: box('.ant-btn:not(.ant-btn-link)'),
      tag: box('.ant-tag'),
      card: box('.ant-card'),
      sider: box('.layout-sider'),
      title: box('.page-title'),
      sub: box('.page-sub'),
    },
    tables: document.querySelectorAll('.ant-table').length,
    rows: document.querySelectorAll('.ant-table-tbody > tr.ant-table-row').length,
    buttons: document.querySelectorAll('.ant-btn').length,
    tags: document.querySelectorAll('.ant-tag').length,
    contrastIssues: contrastIssues.sort((a, b) => a.ratio - b.ratio).slice(0, 15),
    contrastIssueCount: contrastIssues.length,
  };
};

async function shoot(page, name, opts = {}) {
  await page.waitForTimeout(opts.wait ?? 900);
  if (opts.metrics !== false) {
    try {
      const m = await page.evaluate(METRICS_JS);
      metrics.push({ name, ...m, errors: pageErrors.slice() });
      pageErrors.length = 0;
    } catch (e) { console.log('metrics fail', name, e.message); }
  }
  await page.screenshot({ path: path.join(OUT, name + '.png'), fullPage: !!opts.full });
  console.log('shot', name);
}

const metrics = [];
const pageErrors = [];

(async () => {
  const browser = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true, args: ['--disable-gpu', '--force-device-scale-factor=1'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1, locale: 'zh-CN' });
  const page = await ctx.newPage();
  page.on('pageerror', (e) => pageErrors.push(String(e).slice(0, 200)));
  page.on('console', (m) => { if (m.type() === 'error') pageErrors.push('console: ' + m.text().slice(0, 160)); });

  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(800);
  await shoot(page, '01-login');
  await page.click('button[type=submit]');
  await page.waitForURL('**/todos', { timeout: 15000 });
  await page.waitForTimeout(1500);

  // 数据探测
  const reqs = await page.evaluate(async () => {
    const r = await fetch('/api/v1/requirements?archived=false', { headers: { Authorization: 'Bearer ' + localStorage.getItem('aird_token') } });
    return (await r.json()).data;
  });
  const repos = await page.evaluate(async () => {
    const r = await fetch('/api/v1/repos', { headers: { Authorization: 'Bearer ' + localStorage.getItem('aird_token') } });
    return (await r.json()).data;
  });
  const pick = (prefixes) => {
    for (const p of prefixes) { const hit = reqs.find((r) => String(r.status).startsWith(p)); if (hit) return hit; }
    return reqs[0];
  };
  const req4 = pick(['FEATURE_STORY']);
  const req5 = pick(['CODE_GEN', 'UNIT_TEST', 'API_CASE']);
  const repoId = repos && repos[0] ? repos[0].id : null;
  fs.writeFileSync(path.join(__dirname, 'probe.json'), JSON.stringify({ reqs: reqs.map(r => ({ id: r.id, code: r.code, status: r.status })), repoId }, null, 2));

  const go = async (p, name, opts = {}) => {
    try {
      await page.goto(BASE + p, { waitUntil: 'domcontentloaded', timeout: 20000 });
      await page.waitForTimeout(600);
      await shoot(page, name, opts);
    } catch (e) { console.log('FAIL', name, e.message); }
  };

  await go('/todos', '02-workbench-admin', { full: true });
  await go('/requirements', '03-requirements-list', { full: true });
  // 只看已完成
  try {
    await page.getByText('只看已完成').first().click();
    await shoot(page, '04-requirements-completed-filter');
    await page.getByText('全部', { exact: true }).first().click();
  } catch (e) { console.log('filter fail', e.message); }
  // 上传弹窗
  try {
    await page.getByRole('button', { name: /上传需求/ }).click();
    await page.waitForTimeout(600);
    await shoot(page, '05-upload-modal');
    await page.keyboard.press('Escape');
    await page.waitForTimeout(400);
  } catch (e) { console.log('modal fail', e.message); }
  await go(`/requirements/${req4.id}`, '06-requirement-detail-4', { full: true });
  await go(`/requirements/${req4.id}/delivery-setting`, '07-delivery-setting', { full: true });
  if (req5 && req5.id !== req4.id) await go(`/requirements/${req5.id}`, '08-requirement-detail-5', { full: true });
  await go('/plans', '09-plans', { full: true });
  await go('/submit-test', '10-submit-test', { full: true });
  await go('/sprints', '11-sprints', { full: true });
  await go('/release', '12-release', { full: true });
  await go('/repos', '13-repos', { full: true });
  if (repoId) await go(`/repos/${repoId}`, '14-repo-detail', { full: true });
  await go('/skill-manage', '15-skill-manage', { full: true });
  await go('/template-manage', '16-template-manage', { full: true });
  await go('/my-git-credential', '17-git-credential');
  await go('/system-manage/users', '18-system-users', { full: true });
  await go('/system-manage/roles', '19-system-roles');
  await go('/system-manage/model', '20-system-model');
  await go('/system-manage/codegen', '21-system-codegen', { full: true });
  await go('/system-manage/datapurge', '22-system-datapurge', { full: true });
  await go('/system-manage/dbstatus', '23-system-dbstatus');
  await go('/system-manage/audit', '24-system-audit', { full: true });

  // 1280 窄屏（复用登录态）
  const state = await ctx.storageState();
  const ctx2 = await browser.newContext({ viewport: { width: 1280, height: 800 }, storageState: state, locale: 'zh-CN' });
  const p2 = await ctx2.newPage();
  p2.on('pageerror', (e) => pageErrors.push(String(e).slice(0, 200)));
  const go2 = async (p, name) => {
    try {
      await p2.goto(BASE + p, { waitUntil: 'domcontentloaded', timeout: 20000 });
      await p2.waitForTimeout(900);
      try { const m = await p2.evaluate(METRICS_JS); metrics.push({ name, ...m }); } catch (e) {}
      await p2.screenshot({ path: path.join(OUT, name + '.png'), fullPage: false });
      console.log('shot', name);
    } catch (e) { console.log('FAIL', name, e.message); }
  };
  await go2('/todos', '25-1280-workbench');
  await go2('/requirements', '26-1280-requirements');
  await go2(`/requirements/${req4.id}`, '27-1280-detail');
  await go2('/system-manage/audit', '28-1280-audit');

  fs.writeFileSync(path.join(__dirname, 'metrics.json'), JSON.stringify(metrics, null, 2));
  console.log('pages=', metrics.length, 'errors=', pageErrors.length);
  await browser.close();
})();
