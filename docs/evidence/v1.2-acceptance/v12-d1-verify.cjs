/* D1 页头复验：覆盖内容最长的页面 + 三档 + 滚动健全性
 * 用法：node v12-d1-verify.cjs [--base=http://127.0.0.1:8080]
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const argv = Object.fromEntries(process.argv.slice(2).map((a) => {
  const m = a.match(/^--([^=]+)=(.*)$/); return m ? [m[1], m[2]] : [a.replace(/^--/, ''), 'true'];
}));
const BASE = argv.base || 'http://127.0.0.1:8080';
const OUT = __dirname;
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const results = [];
const rec = (c, pass, d) => { results.push({ case: c, pass, detail: d }); console.log(`${pass ? 'PASS' : 'FAIL'}  ${c}  ${JSON.stringify(d)}`); };

const PAGES = [
  { n: '工作台', p: '/todos' }, { n: '需求管理', p: '/requirements' },
  { n: '提测管理', p: '/submit-test' }, { n: '迭代管理', p: '/sprints' },
  { n: '投产计划', p: '/release' }, { n: '计划管理', p: '/plans' },
  { n: '用户管理', p: '/system' }, { n: '审计日志', p: '/system-manage/audit' },
  { n: '需求详情', p: null }, // 运行时填
];

const PROBE = () => {
  const R = (e) => (e ? e.getBoundingClientRect() : null);
  const h = document.querySelector('.layout-header');
  const content = document.querySelector('.layout-content');
  const shell = document.querySelector('.content-shell');
  const badge = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge');
  const tbls = [...new Set([...document.querySelectorAll('.ant-table table')].map((t) => Math.round(R(t).width)))];
  const pag = [...document.querySelectorAll('.ant-pagination')];
  const cs = h ? getComputedStyle(h) : null;
  return {
    headerRectH: h ? Math.round(R(h).height) : null,
    headerComputedH: cs ? cs.height : null,
    headerFlexShrink: cs ? cs.flexShrink : null,
    headerFlex: cs ? cs.flex : null,
    badge: badge ? { h: Math.round(R(badge).height), clip: badge.scrollWidth > badge.clientWidth + 1,
      ws: getComputedStyle(badge).whiteSpace, text: (badge.innerText || '').replace(/\s+/g, ' ').trim() } : null,
    shellW: shell ? Math.round(R(shell).width) : null,
    tables: tbls,
    pag: pag.map((p) => ({
      itemH: [...new Set([...p.querySelectorAll('li.ant-pagination-item')].map((i) => Math.round(R(i).height)))],
      font: [...new Set([...p.querySelectorAll('li.ant-pagination-item')].map((i) => getComputedStyle(i).fontSize))],
      size: (p.querySelector('.ant-pagination-options .ant-select-selection-item') || {}).innerText,
      total: (p.querySelector('.ant-pagination-total-text') || {}).innerText,
    })),
    // 滚动健全性：内容超高时应在 .layout-content 内滚动，页头不参与收缩
    contentScroll: content ? { scrollH: content.scrollHeight, clientH: content.clientHeight,
      canScroll: content.scrollHeight > content.clientHeight + 1, overflowY: getComputedStyle(content).overflowY } : null,
    docOverflowX: Math.max(0, document.documentElement.scrollWidth - document.documentElement.clientWidth),
    docScrollH: document.documentElement.scrollHeight,
    innerH: window.innerHeight,
  };
};

(async () => {
  const browser = await chromium.launch({ executablePath: EDGE, headless: true, channel: 'msedge', args: ['--no-sandbox'] });
  const page = await (await browser.newContext({ viewport: { width: 1440, height: 900 } })).newPage();
  const jsErrors = [];
  page.on('pageerror', (e) => jsErrors.push(String(e).slice(0, 160)));

  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input#username, input[name="username"]', 'admin');
  await page.fill('input#password, input[name="password"]', '123456');
  await page.click('button[type="submit"], button:has-text("登录")');
  await page.waitForFunction(() => !location.pathname.includes('/login'), { timeout: 20000 });

  // 取一条需求 ID 用于详情页（详情页也是长内容页）
  const reqId = await page.evaluate(async () => {
    const t = localStorage.getItem('aird_token');
    const r = await fetch('/api/v1/requirements', { headers: { Authorization: 'Bearer ' + t } });
    const j = await r.json();
    return (j.data || [])[0] && (j.data || [])[0].id;
  });
  if (reqId) PAGES[PAGES.length - 1].p = '/requirements/' + reqId;
  else PAGES.pop();

  const data = {};
  for (const vp of [{ k: '1440', w: 1440, h: 900 }, { k: '2048', w: 2048, h: 1152 }, { k: '2560', w: 2560, h: 1440 }]) {
    await page.setViewportSize({ width: vp.w, height: vp.h });
    data[vp.k] = {};
    for (const pg of PAGES) {
      await page.goto(BASE + pg.p, { waitUntil: 'networkidle' });
      await page.waitForTimeout(1000);
      // 三次采样取稳定
      const s = [];
      for (let i = 0; i < 3; i++) { await page.waitForTimeout(500); s.push(await page.evaluate(PROBE)); }
      const d = s[2];
      data[vp.k][pg.n] = { samples: s.map((x) => x.headerRectH), final: d };

      rec(`${vp.k} ${pg.n} 页头 56px（rect 与 computed 一致）`,
        d.headerRectH === 56 && parseFloat(d.headerComputedH) === 56,
        { rect: d.headerRectH, computed: d.headerComputedH, flex: d.headerFlex, samples: s.map((x) => x.headerRectH) });
      rec(`${vp.k} ${pg.n} 无横向溢出`, d.docOverflowX === 0, { docOverflowX: d.docOverflowX });
      if (d.badge) rec(`${vp.k} ${pg.n} 徽标 22px 不换行不裁切`, d.badge.h === 22 && !d.badge.clip && d.badge.ws === 'nowrap', d.badge);
      for (const p of d.pag) {
        if (p.itemH.length) rec(`${vp.k} ${pg.n} 分页 32/14/每页10`,
          p.itemH.every((x) => x === 32) && p.font.every((x) => x === '14px') && (!p.size || p.size === '10 条/页'), p);
      }
    }
  }

  // 长内容页滚动健全性（1440 最紧张）
  await page.setViewportSize({ width: 1440, height: 900 });
  for (const p of ['/sprints', '/submit-test', '/system-manage/audit']) {
    await page.goto(BASE + p, { waitUntil: 'networkidle' });
    await page.waitForTimeout(1200);
    const d = await page.evaluate(PROBE);
    rec(`1440 ${p} 内容区可内部滚动（页头不参与压缩）`,
      d.contentScroll.overflowY === 'auto' && (d.contentScroll.canScroll ? d.contentScroll.scrollH > d.contentScroll.clientH : true),
      d.contentScroll);
    // 滚到底，确认页头不动、分页可见
    const after = await page.evaluate(() => {
      const c = document.querySelector('.layout-content');
      c.scrollTop = c.scrollHeight;
      const h = document.querySelector('.layout-header');
      const pag = document.querySelector('.ant-pagination');
      return { headerH: Math.round(h.getBoundingClientRect().height), headerTop: Math.round(h.getBoundingClientRect().top),
        pagVisible: pag ? pag.getBoundingClientRect().bottom <= window.innerHeight + 5 : null, scrollTop: c.scrollTop };
    });
    await page.waitForTimeout(300);
    rec(`1440 ${p} 滚到底后页头仍 56px 且在顶部`, after.headerH === 56 && after.headerTop === 0, after);
  }

  // 徽标文案 ↔ REAL_STAGES 一致性（D5）
  await page.setViewportSize({ width: 1440, height: 900 });
  await page.goto(BASE + '/requirements', { waitUntil: 'networkidle' });
  await page.waitForTimeout(1200);
  const d5 = await page.evaluate(async () => {
    const t = localStorage.getItem('aird_token');
    const rs = await (await fetch('/api/v1/ai/runtime-status', { headers: { Authorization: 'Bearer ' + t } })).json();
    const st = rs.data || {};
    const stages = st.stageSkills || [];
    const notApplied = stages.filter((s) => s.applied === false).map((s) => s.order);
    const applied = stages.filter((s) => s.applied === true).map((s) => s.order);
    const b = document.querySelector('[data-testid="ai-mode-badge"], .ai-mode-badge');
    const txt = b ? (b.innerText || '').replace(/\s+/g, ' ').trim() : null;
    const CIRCLED = ['', '①', '②', '③', '④', '⑤', '⑥', '⑦', '⑧', '⑨', '⑩', '⑪'];
    // 从徽标文案里解析「仍为演示」的阶段号
    let badgeOrders = [];
    const numbered = txt && txt.match(/：([①②③④⑤⑥⑦⑧⑨⑩⑪]+)/);
    if (numbered) badgeOrders = [...numbered[1]].map((c) => CIRCLED.indexOf(c));
    const collapsed = txt && txt.match(/共\s*(\d+)\s*个阶段/);
    return { mode: st.mode, applied, notApplied, text: txt, badgeOrders,
      collapsedCount: collapsed ? Number(collapsed[1]) : null, hasTooltip: !!b };
  });
  rec('D5 徽标「仍为演示」阶段号 == 后端 applied=false（未折叠时精确比对）',
    d5.badgeOrders.length
      ? JSON.stringify(d5.badgeOrders) === JSON.stringify(d5.notApplied)
      : d5.collapsedCount === d5.notApplied.length,
    d5);
  rec('D5 ③ SPEC_REVIEW 已被标为真实（不在「仍为演示」列表里）',
    !d5.notApplied.includes(3) && !d5.badgeOrders.includes(3), { notApplied: d5.notApplied, applied: d5.applied });

  fs.writeFileSync(path.join(OUT, 'd1-verify.json'), JSON.stringify({ data, results, jsErrors, d5 }, null, 2));
  const pass = results.filter((r) => r.pass).length;
  console.log(`\n==== ${pass}/${results.length} PASS, ${results.length - pass} FAIL ====`);
  await browser.close();
  process.exit(results.length - pass ? 1 : 0);
})().catch((e) => { console.error(e); process.exit(2); });
