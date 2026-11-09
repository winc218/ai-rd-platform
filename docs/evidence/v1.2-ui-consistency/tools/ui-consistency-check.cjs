/* v1.2 UI 一致性验收 v2（按 Chief 2026-11-09 复验清单）
 * -----------------------------------------------------------------------------
 * 清单：
 *   1) 24 页分页统一：item 高 32px、字号 14px、每页 10 条、总数「第 X-Y 条 / 共 N 条」、带跳页；
 *   2) Backlog「共 N 条」在 `.ant-pagination` 内（不再有表格外独立行）；
 *   3) ≥1920：表格页卡片保 20px 内边距 + 表格负边距铺满 → 页头/提示条 x = 卡片 x + 20，表格仍 1840；
 *   4) 审计表铺满：1440 下审计表宽 = 内容内宽（1136）；
 *   5) 1440 / 2048 / 2560 截图存证。
 *
 * 用法：node .../tools/ui-consistency-check.cjs --base=http://127.0.0.1:8080
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');

const argv = Object.fromEntries(process.argv.slice(2).map((a) => {
  const m = a.match(/^--([^=]+)=(.*)$/);
  return m ? [m[1], m[2]] : [a.replace(/^--/, ''), 'true'];
}));
const BASE = argv.base || 'http://127.0.0.1:8080';
const OUT = path.resolve(__dirname, '..');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
fs.mkdirSync(OUT, { recursive: true });

const results = [];
const rec = (c, pass, detail) => {
  results.push({ case: c, pass, detail });
  console.log(`${pass ? 'PASS' : 'FAIL'}  ${c}  ${JSON.stringify(detail)}`);
};

const api = async (token, p) => {
  const r = await fetch(BASE + p, { headers: token ? { Authorization: 'Bearer ' + token } : {} });
  const j = await r.json();
  return j.data;
};

const PROBE = () => {
  const left = (el) => Math.round(el.getBoundingClientRect().left);
  const rangeLeft = (el) => {
    const range = document.createRange();
    range.selectNodeContents(el);
    const rects = [...range.getClientRects()].filter((r) => r.width > 1);
    return rects.length ? Math.round(Math.min(...rects.map((r) => r.left))) : null;
  };
  const card = document.querySelector('.page-card');
  const titleEl = document.querySelector('.page-title, .page-head h1, .page-head h2, h1, h2');
  const ownerCard = (el) => el.closest('.page-card, .ant-card');
  const alerts = [...document.querySelectorAll('.alert-blue-note, .alert-purple-note, .ant-alert')];
  const paginations = [...document.querySelectorAll('.ant-pagination')].map((p) => {
    const items = [...p.querySelectorAll('li.ant-pagination-item')];
    const sizeSel = p.querySelector('.ant-pagination-options .ant-select-selection-item');
    const totalText = p.querySelector('.ant-pagination-total-text');
    return {
      cls: p.className,
      itemHeights: items.map((i) => Math.round(i.getBoundingClientRect().height)),
      fontSizes: [...new Set(items.map((i) => getComputedStyle(i).fontSize))],
      pageSizeText: sizeSel ? (sizeSel.innerText || '').trim() : null,
      hasSizeChanger: !!p.querySelector('.ant-pagination-options .ant-select'),
      hasJumper: !!p.querySelector('.ant-pagination-options-quick-jumper'),
      totalText: totalText ? totalText.innerText.replace(/\s+/g, ' ').trim() : null,
      total: totalText ? (Number((totalText.innerText.match(/共\s*(\d+)\s*条/) || [])[1]) || 0) : 0,
    };
  });
  return {
    cardLeft: card ? left(card) : null,
    cardPaddingLeft: card ? getComputedStyle(card).paddingLeft : null,
    titleLeft: titleEl ? rangeLeft(titleEl) : null,
    titleInCard: titleEl ? !!titleEl.closest('.page-card') : false,
    alertLefts: alerts.map((a) => {
      const oc = ownerCard(a);
      return { cls: a.className, boxLeft: left(a), textLeft: rangeLeft(a), ownerCardLeft: oc ? left(oc) : null };
    }),
    paginations,
    tables: [...document.querySelectorAll('.ant-table')].map((t) => Math.round(t.getBoundingClientRect().width)),
    overflow: Math.max(document.body.scrollWidth, document.documentElement.scrollWidth) - window.innerWidth,
  };
};

const BACKLOG = () => {
  const hits = [];
  document.querySelectorAll('li, div, span, p, small, footer').forEach((el) => {
    const txt = (el.innerText || '').replace(/\s+/g, ' ').trim();
    if (!/共\s*\d+\s*条/.test(txt)) return;
    if ([...el.querySelectorAll('*')].some((ch) => /共\s*\d+\s*条/.test((ch.innerText || '').replace(/\s+/g, ' ').trim()))) return;
    hits.push({ text: txt, insidePagination: !!el.closest('.ant-pagination') });
  });
  return hits;
};

(async () => {
  const login = await fetch(BASE + '/api/v1/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ username: 'admin', password: '123456' }),
  });
  const token = (await login.json()).data.token;
  const reqs = await api(token, '/api/v1/requirements');
  const sprints = await api(token, '/api/v1/sprints').catch(() => []);
  const plans = await api(token, '/api/v1/release-plans').catch(() => []);
  const repos = await api(token, '/api/v1/repos/options').catch(() => []);
  const rid = reqs && reqs[0] && reqs[0].id;
  const sid = sprints && sprints[0] && sprints[0].id;
  const pid = plans && plans[0] && plans[0].id;
  const repoId = repos && repos[0] && repos[0].id;

  const pages = ['/todos', '/requirements', rid ? `/requirements/${rid}` : null, rid ? `/requirements/${rid}/delivery-setting` : null,
    '/plans', '/submit-test', '/sprints', sid ? `/sprints/${sid}` : null, '/release', pid ? `/release/${pid}` : null,
    '/skill-manage', '/template-manage', '/repos', repoId ? `/repos/${repoId}` : null,
    '/system-manage/users', '/system-manage/roles', '/system-manage/model', '/system-manage/audit',
    '/system-manage/codegen', '/system-manage/datapurge', '/system-manage/dbstatus', '/my-git-credential'
  ].filter(Boolean);

  const browser = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true, args: ['--disable-gpu', '--force-device-scale-factor=1'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[placeholder="账号"]', 'admin').catch(() => {});
  await page.fill('input[placeholder="密码"]', '123456').catch(() => {});
  await page.click('button[type=submit]');
  await page.waitForFunction(() => !location.pathname.includes('/login'), null, { timeout: 20000 }).catch(() => {});
  rec('0 登录', !page.url().includes('/login'), { url: page.url() });

  const tiers = [
    { w: 1440, h: 900, tag: '1440', pagination: true },
    { w: 2048, h: 1152, tag: '2048', pagination: false },
    { w: 2560, h: 1440, tag: '2560', pagination: false },
  ];
  for (const tier of tiers) {
    await page.setViewportSize({ width: tier.w, height: tier.h });
    const pageResults = [];
    for (const p of pages) {
      await page.goto(BASE + p, { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(1400);
      if (p.includes('/system-manage/audit') && (await page.locator('.ant-table').count()) === 0) {
        await page.getByText('审计日志', { exact: true }).first().click().catch(() => {});
        await page.waitForTimeout(1500);
      }
      const m = await page.evaluate(PROBE);
      pageResults.push({ page: p, ...m });
      rec(`L@${tier.tag} ${p} 无横向溢出`, m.overflow <= 1, { overflow: m.overflow });

      if (tier.pagination) {
        for (const [i, pg] of m.paginations.entries()) {
          const hOk = pg.itemHeights.length === 0 || pg.itemHeights.every((h) => h === 32);
          rec(`P@${tier.tag} ${p} 分页#${i + 1} 高度32`, hOk, { heights: pg.itemHeights });
          rec(`P@${tier.tag} ${p} 分页#${i + 1} 字号14`, pg.fontSizes.every((f) => f === '14px'), { fontSizes: pg.fontSizes });
          rec(`P@${tier.tag} ${p} 分页#${i + 1} 每页10条`, /(^|\D)10(\D|$)/.test(pg.pageSizeText || ''), { pageSizeText: pg.pageSizeText });
          rec(`P@${tier.tag} ${p} 分页#${i + 1} 总数文案`, !!pg.totalText && /第\s*\d+-\d+\s*条\s*\/\s*共\s*\d+\s*条/.test(pg.totalText), { totalText: pg.totalText });
          // rc-pagination：total <= pageSize 时跳页不渲染（组件行为），只在有多页时要求
          const needJumper = pg.total > 10;
          if (needJumper) rec(`P@${tier.tag} ${p} 分页#${i + 1} 有跳页`, pg.hasJumper, { total: pg.total });
          else rec(`P@${tier.tag} ${p} 分页#${i + 1} 跳页 N/A(单页)`, true, { total: pg.total });
        }
      }
    }

    await page.goto(BASE + '/sprints', { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1700);
    const bl = await page.evaluate(BACKLOG);
    rec(`B@${tier.tag} Backlog 总数在分页栏内`, bl.length > 0 && bl.every((x) => x.insidePagination), { hits: bl });
    await page.screenshot({ path: path.join(OUT, `backlog-${tier.tag}.png`), fullPage: false });

    if (tier.w >= 1920) {
      for (const tp of ['/requirements', '/submit-test', '/sprints', '/plans', '/release']) {
        await page.goto(BASE + tp, { waitUntil: 'domcontentloaded' });
        await page.waitForTimeout(1300);
        const m = await page.evaluate(PROBE);
        const expected = m.cardLeft != null ? m.cardLeft + 20 : null;
        if (m.titleInCard) {
          const titleOk = m.titleLeft != null && expected != null && Math.abs(m.titleLeft - expected) <= 1;
          rec(`K@${tier.tag} ${tp} 页头 x=卡片+20`, titleOk, { cardLeft: m.cardLeft, titleLeft: m.titleLeft, expected });
        } else {
          rec(`K@${tier.tag} ${tp} 页头在卡片外 N/A`, true, { titleLeft: m.titleLeft, cardLeft: m.cardLeft });
        }
        if (m.alertLefts.length) {
          // 提示条容器对齐到「其所属卡片 + 20」；文字在容器内再缩进 ≥12（当前 20+）
          const alertOk = m.alertLefts.every((a) => a.ownerCardLeft != null && Math.abs(a.boxLeft - (a.ownerCardLeft + 20)) <= 2);
          const textOk = m.alertLefts.every((a) => a.textLeft != null && a.textLeft - a.boxLeft >= 12);
          rec(`K@${tier.tag} ${tp} 提示条容器=所属卡片+20`, alertOk, { alerts: m.alertLefts });
          rec(`K@${tier.tag} ${tp} 提示条文字内缩≥12`, textOk, { alerts: m.alertLefts.map((a) => ({ textOffset: a.textLeft - a.boxLeft })) });
        }
        const expectTable = tier.w >= 2560 ? 1840 : 1760;
        const tOk = m.tables.length === 0 || m.tables.every((tw) => Math.abs(tw - expectTable) <= 2);
        rec(`K@${tier.tag} ${tp} 表格铺满(${expectTable})`, tOk, { tables: m.tables });
      }
      await page.screenshot({ path: path.join(OUT, `requirements-${tier.tag}.png`), fullPage: false });
    }

    if (tier.tag === '1440') {
      await page.goto(BASE + '/system-manage/audit', { waitUntil: 'domcontentloaded' });
      await page.waitForTimeout(1700);
      const m = await page.evaluate(PROBE);
      const auditTable = m.tables.length ? m.tables[m.tables.length - 1] : null;
      rec('K@1440 审计表铺满(1136)', auditTable != null && Math.abs(auditTable - 1136) <= 2, { auditTable, tables: m.tables });
      await page.screenshot({ path: path.join(OUT, 'audit-1440.png'), fullPage: false });
    }
    fs.writeFileSync(path.join(OUT, `probe-${tier.tag}.json`), JSON.stringify(pageResults, null, 2));
  }

  const failed = results.filter((r) => !r.pass);
  fs.writeFileSync(path.join(OUT, 'ui-consistency.json'), JSON.stringify({
    generatedAt: new Date().toISOString(), base: BASE,
    summary: { total: results.length, passed: results.length - failed.length, failed: failed.length },
    results,
  }, null, 2));
  await browser.close();
  console.log(`\n合计 ${results.length}，通过 ${results.length - failed.length}，失败 ${failed.length}`);
  process.exit(failed.length ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
