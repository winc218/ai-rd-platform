/* A/C 历史方案渲染（5 屏各 1 态）。B 已改为「展开/收起」两态，见 render-collapsible.cjs。 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const OUT = path.resolve(__dirname, '../../ai-rd-platform/docs/design/v1.1');
const NAMES = { 1: '需求管理', 2: '需求详情', 3: '我的待办', 4: '提测管理', 5: '审计日志' };

(async () => {
  const b = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true, args: ['--force-device-scale-factor=1'] });
  const ctx = await b.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1, locale: 'zh-CN' });
  const p = await ctx.newPage();
  const errs = [];
  p.on('pageerror', (e) => errs.push(String(e).slice(0, 200)));
  p.on('console', (m) => { if (m.type() === 'error') errs.push('console:' + m.text().slice(0, 160)); });
  const file = 'file:///' + path.join(OUT, 'preview.html').replace(/\\/g, '/');
  const issues = [];
  for (const dir of ['A', 'C']) {
    for (let i = 1; i <= 5; i++) {
      await p.goto(`${file}?dir=${dir}&screen=${i}`);
      await p.evaluate(() => document.fonts.ready);
      await p.addStyleTag({ content: '*,*::before,*::after{animation:none!important;transition:none!important;caret-color:transparent!important}' });
      await p.waitForTimeout(220);
      const m = await p.evaluate(() => {
        const s = document.querySelector('.screen.show');
        if (!s) return { err: 'no screen' };
        const c = s.querySelector('.content');
        const r = s.getBoundingClientRect();
        return {
          w: Math.round(r.width), h: Math.round(r.height),
          bodyScrollH: document.documentElement.scrollHeight,
          contentScrollW: c ? c.scrollWidth : 0, contentClientW: c ? c.clientWidth : 0,
          contentScrollH: c ? c.scrollHeight : 0, contentClientH: c ? c.clientHeight : 0,
        };
      });
      if (m.err || m.w !== 1440 || m.h !== 900) issues.push(`${dir}/${i} ${JSON.stringify(m)}`);
      if (m.contentScrollW > m.contentClientW + 1) issues.push(`${dir}/${i} content 横向溢出 ${m.contentScrollW - m.contentClientW}px`);
      if (m.contentScrollH > m.contentClientH + 1) issues.push(`${dir}/${i} content 纵向溢出 ${m.contentScrollH - m.contentClientH}px`);
      // 2026-11-07 回归：待办列表同列对齐（状态文字右边缘 / 按钮左边缘，跨度必须 ≤1px）
      if (i === 3) {
        const al = await p.evaluate(() => ({
          btn: [...document.querySelectorAll('.screen.show .todo .right .btn')]
            .map((e) => Math.round(e.getBoundingClientRect().left)),
          span: [...document.querySelectorAll('.screen.show .todo .right .small')]
            .map((e) => Math.round(e.getBoundingClientRect().right)),
        }));
        const sp = (a) => (a.length ? Math.max(...a) - Math.min(...a) : 0);
        console.log(`  align ${dir}/3 btnSpread=${sp(al.btn)}px spanSpread=${sp(al.span)}px`);
        if (sp(al.btn) > 1) issues.push(`${dir}/3 待办按钮左边缘不对齐，跨度 ${sp(al.btn)}px：${al.btn}`);
        if (sp(al.span) > 1) issues.push(`${dir}/3 待办状态文字右边缘不对齐，跨度 ${sp(al.span)}px：${al.span}`);
      }
      const name = `${dir}/${String(i).padStart(2, '0')}-${NAMES[i]}.png`;
      await p.screenshot({ path: path.join(OUT, name) });
      console.log('shot', name, `${m.contentScrollW}x${m.contentScrollH}`);
    }
  }
  console.log('errors', errs.length, errs.slice(0, 5));
  console.log('issues', issues.length); issues.forEach((x) => console.log(' -', x));
  await b.close();
})();
