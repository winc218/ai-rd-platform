/* 诊断：A3 后置确认、B1 审计动作列、B2 交付设定页文本 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const BASE = 'http://127.0.0.1:8080';
const OUT = path.resolve(__dirname);
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';

const api = async (token, method, p, body) => {
  const headers = token ? { Authorization: 'Bearer ' + token } : {};
  headers['Content-Type'] = 'application/json';
  const r = await fetch(BASE + p, { method, headers, body: body ? JSON.stringify(body) : undefined });
  const t = await r.text();
  let d = null; try { d = JSON.parse(t); } catch (e) {}
  return { code: r.status, data: d };
};

(async () => {
  const login = await api(null, 'POST', '/api/v1/auth/login', { username: 'admin', password: '123456' });
  const token = login.data.data.token;
  const out = {};

  // 取最近一条 ④ 待确认需求（A3 造的那条）
  const list = await api(token, 'GET', '/api/v1/requirements');
  const pending = (list.data.data || []).filter((x) => x.status === 'FEATURE_STORY_PENDING_CONFIRM');
  out.pending = pending.map((x) => ({ id: x.id, code: x.code, status: x.status }));
  if (pending[0]) {
    const id = pending[0].id;
    out.scope = (await api(token, 'GET', `/api/v1/requirements/${id}/repo-scope`)).data.data;
    // 直接 API 确认，看后端是否放行
    const c = await api(token, 'POST', `/api/v1/requirements/${id}/stages/FEATURE_STORY/confirm`, { comment: 'diag' });
    out.confirmApi = { code: c.code, message: c.data && c.data.message };
    await new Promise((r) => setTimeout(r, 1500));
    const list2 = await api(token, 'GET', '/api/v1/requirements');
    out.statusAfterApiConfirm = (list2.data.data || []).find((x) => x.id === id)?.status;
    out.reqId = id;
  }

  // 审计动作列：抓原始动作值与显示值
  const auditPage = await api(token, 'GET', '/api/v1/audit-logs?page=1&size=20');
  out.auditActions = [...new Set((auditPage.data.data.records || []).map((r) => r.action))];
  out.auditTotal = auditPage.data.data.total;

  const browser = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true, args: ['--disable-gpu'] });
  const ctx = await browser.newContext({ viewport: { width: 1440, height: 900 } });
  const page = await ctx.newPage();
  await page.goto(BASE + '/login', { waitUntil: 'domcontentloaded' });
  await page.fill('input[placeholder="账号"]', 'admin').catch(() => {});
  await page.fill('input[placeholder="密码"]', '123456').catch(() => {});
  await page.click('button[type=submit]');
  await page.waitForFunction(() => !location.pathname.includes('/login'), null, { timeout: 20000 }).catch(() => {});

  // 审计页表格表头与首行
  await page.goto(BASE + '/system-manage/audit', { waitUntil: 'domcontentloaded' });
  await page.waitForTimeout(1800);
  out.auditHeaders = await page.evaluate(() => [...document.querySelectorAll('.ant-table-thead th')].map((th) => th.innerText.trim()));
  out.auditFirstRows = await page.evaluate(() => [...document.querySelectorAll('.ant-table-tbody tr.ant-table-row')].slice(0, 3)
    .map((r) => [...r.querySelectorAll('td')].map((td) => td.innerText.trim())));
  fs.writeFileSync(path.join(OUT, 'diag-audit.png'), await page.screenshot());

  // 交付设定页全文
  const targetId = out.reqId || (pending[0] && pending[0].id);
  if (targetId) {
    await page.goto(`${BASE}/requirements/${targetId}/delivery-setting`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(2500);
    out.deliveryText = await page.evaluate(() => document.body.innerText.slice(0, 2000));
    fs.writeFileSync(path.join(OUT, 'diag-delivery.png'), await page.screenshot());
  }
  // ④ 详情页按钮文案
  if (targetId) {
    await page.goto(`${BASE}/requirements/${targetId}`, { waitUntil: 'domcontentloaded' });
    await page.waitForTimeout(1800);
    out.detailButtons = await page.evaluate(() => [...document.querySelectorAll('button')].map((b) => b.innerText.trim()).filter(Boolean).slice(0, 25));
  }

  await browser.close();
  fs.writeFileSync(path.join(OUT, 'diag.json'), JSON.stringify(out, null, 2));
  console.log(JSON.stringify(out, null, 2).slice(0, 3500));
})().catch((e) => { console.error(e); process.exit(2); });
