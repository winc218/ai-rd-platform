/* 复核 A3：关联后 ④ 确认是否可点/可推进；B2：用有仓库的需求复验 Mock 中性提示 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const BASE = 'http://127.0.0.1:8080';
const OUT = path.resolve(__dirname);
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';

const api = async (token, method, p, body, isForm) => {
  const headers = token ? { Authorization: 'Bearer ' + token } : {};
  if (!isForm) headers['Content-Type'] = 'application/json';
  const r = await fetch(BASE + p, { method, headers, body: isForm ? body : (body ? JSON.stringify(body) : undefined) });
  const t = await r.text();
  let d = null; try { d = JSON.parse(t); } catch (e) {}
  return { code: r.status, data: d };
};

(async () => {
  const login = await api(null, 'POST', '/api/v1/auth/login', { username: 'admin', password: '123456' });
  const token = login.data.data.token;
  const out = {};

  // --- 造一条全新 ④ 待确认需求 ---
  const plans = await api(token, 'GET', '/api/v1/plans');
  const fd = new FormData();
  fd.append('planId', String(plans.data.data[0].id));
  fd.append('title', 'A3复测-' + Date.now());
  fd.append('file', new Blob(['A3 关联后确认复测'], { type: 'text/plain' }), 'r.txt');
  const up = await api(token, 'POST', '/api/v1/requirements', fd, true);
  const reqId = up.data.data.id;
  await api(token, 'POST', `/api/v1/requirements/${reqId}/stages/REQ_REVIEW/confirm`, { comment: 'ok' });
  for (let i = 0; i < 60; i++) {
    const l = await api(token, 'GET', '/api/v1/requirements');
    if ((l.data.data || []).find((x) => x.id === reqId)?.status === 'SPEC_PENDING_REVIEW') break;
    await new Promise((r) => setTimeout(r, 700));
  }
  await api(token, 'POST', `/api/v1/requirements/${reqId}/stages/SPEC_REVIEW/confirm`, { comment: 'ok' });
  for (let i = 0; i < 90; i++) {
    const l = await api(token, 'GET', '/api/v1/requirements');
    if ((l.data.data || []).find((x) => x.id === reqId)?.status === 'FEATURE_STORY_PENDING_CONFIRM') break;
    await new Promise((r) => setTimeout(r, 700));
  }
  out.reqId = reqId;

  const browser = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true, args: ['--disable-gpu'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[placeholder="账号"]', 'admin').catch(() => {});
  await page.fill('input[placeholder="密码"]', '123456').catch(() => {});
  await page.click('button[type=submit]');
  await page.waitForFunction(() => !location.pathname.includes('/login'), null, { timeout: 20000 }).catch(() => {});

  await page.goto(`${BASE}/requirements/${reqId}`, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1800);
  const confirmBtn = page.getByRole('button', { name: /确认特性与故事/ }).first();
  out.btnBefore = { count: await confirmBtn.count(), text: await confirmBtn.innerText().catch(() => null), disabled: await confirmBtn.isDisabled().catch(() => null) };
  await confirmBtn.click().catch(() => {});
  await page.waitForTimeout(1200);
  out.drawerOpened = await page.locator('[data-testid="repo-drawer"]').count();

  // 选仓库 → 关联并确认
  const drawer = page.locator('.ant-drawer-content').last();
  await drawer.locator('.ant-select').first().click().catch(() => {});
  await page.waitForTimeout(400);
  await page.locator('.ant-select-item-option').first().click().catch(() => {});
  await page.waitForTimeout(300);
  await drawer.getByRole('button', { name: '关联并确认' }).click().catch(() => {});
  await page.waitForTimeout(2500);
  out.toast = await page.evaluate(() => [...document.querySelectorAll('.ant-message-notice-content')].map((n) => n.innerText.trim()));
  out.drawerAfter = await page.locator('[data-testid="repo-drawer"]').count();
  out.scopeAfterLink = (await api(token, 'GET', `/api/v1/requirements/${reqId}/repo-scope`)).data.data;

  // 关键复测：关联后按钮状态与点击效果
  const btn2 = page.getByRole('button', { name: /确认特性与故事/ }).first();
  out.btnAfter = { count: await btn2.count(), text: await btn2.innerText().catch(() => null), disabled: await btn2.isDisabled().catch(() => null) };
  await page.screenshot({ path: path.join(OUT, 'diag-a3-after-link.png') });
  await btn2.click().catch(() => {});
  await page.waitForTimeout(3000);
  out.toastAfterConfirm = await page.evaluate(() => [...document.querySelectorAll('.ant-message-notice-content')].map((n) => n.innerText.trim()));
  const l3 = await api(token, 'GET', '/api/v1/requirements');
  out.statusAfterUiConfirm = (l3.data.data || []).find((x) => x.id === reqId)?.status;
  await page.screenshot({ path: path.join(OUT, 'diag-a3-after-confirm.png') });

  // 若 UI 未推进，刷新后再试一次（判断是否只是页面未刷新）
  if (out.statusAfterUiConfirm === 'FEATURE_STORY_PENDING_CONFIRM') {
    await page.reload({ waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2000);
    const btn3 = page.getByRole('button', { name: /确认特性与故事/ }).first();
    out.btnAfterReload = { count: await btn3.count(), disabled: await btn3.isDisabled().catch(() => null) };
    await btn3.click().catch(() => {});
    await page.waitForTimeout(3000);
    const l4 = await api(token, 'GET', '/api/v1/requirements');
    out.statusAfterReloadClick = (l4.data.data || []).find((x) => x.id === reqId)?.status;
    await page.screenshot({ path: path.join(OUT, 'diag-a3-reload-click.png') });
  }

  // --- B2：用有仓库的需求（种子 R4）复验 ---
  const all = (await api(token, 'GET', '/api/v1/requirements')).data.data;
  const withRepos = all.find((x) => x.code === 'REQ-PLAN2026001-003') || all[0];
  await page.goto(`${BASE}/requirements/${withRepos.id}/delivery-setting`, { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(2200);
  const txt = await page.evaluate(() => document.body.innerText);
  out.b2 = {
    code: withRepos.code,
    hasMockTitle: txt.includes('Mock 演示模式：提交身份未就绪不会真正阻断代码生成'),
    hasBlockingWord: txt.includes('将阻断'),
    hasNeutralBody: txt.includes('演示环境可继续'),
  };
  await page.screenshot({ path: path.join(OUT, 'diag-b2-delivery.png') });

  // --- B1：动作列裸枚举统计 ---
  await page.goto(BASE + '/system-manage/audit', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1800);
  out.b1 = await page.evaluate(() => {
    const rows = [...document.querySelectorAll('.ant-table-tbody tr.ant-table-row')];
    const actions = rows.map((r) => r.querySelectorAll('td')[2]?.innerText.trim() || '');
    const raw = actions.filter((a) => /^[A-Z][A-Z0-9_]{3,}$/.test(a));
    return { rows: rows.length, rawCount: raw.length, rawSample: [...new Set(raw)].slice(0, 10) };
  });

  await browser.close();
  fs.writeFileSync(path.join(OUT, 'diag2.json'), JSON.stringify(out, null, 2));
  console.log(JSON.stringify(out, null, 2).slice(0, 3000));
})().catch((e) => { console.error(e); process.exit(2); });
