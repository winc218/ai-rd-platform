/* 渲染 B + 可折叠侧边栏：5 屏 × 展开/收起，1440×900
 * 断言：侧栏 224/64、内容区 1216/1376、待办同列坐标 ≤1px、无溢出、tooltip 存在
 */
const { chromium } = require('playwright-core');
const fs = require('fs');
const path = require('path');
const EDGE = 'C:\\Program Files (x86)\\Microsoft\\Edge\\Application\\msedge.exe';
const OUT = path.resolve(__dirname, '../../ai-rd-platform/docs/design/v1.1');
const NAMES = { 1: '需求管理', 2: '需求详情', 3: '我的待办', 4: '提测管理', 5: '审计日志' };
const STATES = { expanded: '展开', collapsed: '收起' };
const EXPECT = { expanded: { sider: 224, content: 1216 }, collapsed: { sider: 64, content: 1376 } };

(async () => {
  const b = await chromium.launch({ channel: 'msedge', executablePath: EDGE, headless: true, args: ['--force-device-scale-factor=1'] });
  const ctx = await b.newContext({ viewport: { width: 1440, height: 900 }, deviceScaleFactor: 1, locale: 'zh-CN' });
  const p = await ctx.newPage();
  const errs = [];
  p.on('pageerror', (e) => errs.push(String(e).slice(0, 200)));
  p.on('console', (m) => { if (m.type() === 'error') errs.push('console:' + m.text().slice(0, 160)); });
  const file = 'file:///' + path.join(OUT, 'preview.html').replace(/\\/g, '/');
  const issues = [];
  const rows = [];
  for (const state of ['expanded', 'collapsed']) {
    for (let i = 1; i <= 5; i++) {
      await p.goto(`${file}?dir=B&screen=${i}&state=${state}`);
      await p.evaluate(() => document.fonts.ready);
      await p.addStyleTag({ content: '*,*::before,*::after{animation:none!important;transition:none!important;caret-color:transparent!important}' });
      await p.waitForTimeout(240);
      const m = await p.evaluate(() => {
        const s = document.querySelector('.screen.show');
        if (!s) return { err: 'no screen' };
        const side = s.querySelector('.sider');
        const c = s.querySelector('.content');
        const r = s.getBoundingClientRect();
        const btn = s.querySelector('.collapse-btn');
        return {
          w: Math.round(r.width), h: Math.round(r.height),
          siderW: side ? Math.round(side.getBoundingClientRect().width) : null,
          contentW: c ? c.clientWidth : null,
          contentScrollW: c ? c.scrollWidth : null,
          contentClientH: c ? c.clientHeight : null,
          contentScrollH: c ? c.scrollHeight : null,
          toggleLabel: btn ? btn.getAttribute('aria-label') : null,
          toggleExpanded: btn ? btn.getAttribute('aria-expanded') : null,
          iconTitleCount: side ? side.querySelectorAll('a[title]').length : 0,
          activeAria: side && side.querySelector('a.on') ? side.querySelector('a.on').getAttribute('aria-label') : null,
        };
      });
      if (m.err) { issues.push(`${state}/${i} ${JSON.stringify(m)}`); continue; }
      if (m.w !== 1440 || m.h !== 900) issues.push(`${state}/${i} 画布 ${m.w}x${m.h}`);
      if (m.siderW !== EXPECT[state].sider) issues.push(`${state}/${i} 侧栏 ${m.siderW} != ${EXPECT[state].sider}`);
      if (m.contentW !== EXPECT[state].content) issues.push(`${state}/${i} 内容区 ${m.contentW} != ${EXPECT[state].content}`);
      if (m.contentScrollW > m.contentW + 1) issues.push(`${state}/${i} 内容横向溢出 ${m.contentScrollW - m.contentW}px`);
      if (m.contentScrollH > m.contentClientH + 1) issues.push(`${state}/${i} 内容纵向溢出 ${m.contentScrollH - m.contentClientH}px`);
      if (state === 'collapsed' && m.iconTitleCount < 10) issues.push(`${state}/${i} 收起态图标 title 缺失：${m.iconTitleCount}`);
      if (state === 'collapsed' && !m.activeAria) issues.push(`${state}/${i} 收起态选中项缺少 aria-label`);
      if (m.toggleLabel !== (state === 'collapsed' ? '展开菜单' : '收起菜单')) issues.push(`${state}/${i} 切换按钮 aria-label=${m.toggleLabel}`);
      if (m.toggleExpanded !== String(state === 'expanded')) issues.push(`${state}/${i} aria-expanded=${m.toggleExpanded}`);

      let align = null;
      if (i === 3) {
        const al = await p.evaluate(() => ({
          btn: [...document.querySelectorAll('.screen.show .todo .right .btn')].map((e) => Math.round(e.getBoundingClientRect().left)),
          span: [...document.querySelectorAll('.screen.show .todo .right .small')].map((e) => Math.round(e.getBoundingClientRect().right)),
        }));
        const sp = (a) => (a.length ? Math.max(...a) - Math.min(...a) : 0);
        align = { btnSpread: sp(al.btn), spanSpread: sp(al.span), btn: al.btn, span: al.span };
        if (align.btnSpread > 1) issues.push(`${state}/3 待办按钮左边缘不齐：${align.btnSpread}px ${JSON.stringify(al.btn)}`);
        if (align.spanSpread > 1) issues.push(`${state}/3 待办状态右边缘不齐：${align.spanSpread}px ${JSON.stringify(al.span)}`);
        console.log(`  align ${state} btnSpread=${align.btnSpread}px spanSpread=${align.spanSpread}px`);
      }

      const name = `${String(i).padStart(2, '0')}-${NAMES[i]}-${STATES[state]}.png`;
      await p.screenshot({ path: path.join(OUT, 'B', name) });
      rows.push({ state, screen: i, name, siderW: m.siderW, contentW: m.contentW, iconTitleCount: m.iconTitleCount, align });
      console.log('shot', 'B/' + name, `sider=${m.siderW} content=${m.contentW}`);
    }
  }
  // 删除旧的 5 张无状态命名（已被两态命名替代）
  for (let i = 1; i <= 5; i++) {
    const old = path.join(OUT, 'B', `${String(i).padStart(2, '0')}-${NAMES[i]}.png`);
    if (fs.existsSync(old)) { fs.unlinkSync(old); console.log('removed old', path.basename(old)); }
  }
  const result = { generatedAt: new Date().toISOString(), issues, errors: errs, rows };
  fs.mkdirSync(path.join(OUT, 'tools'), { recursive: true });
  fs.writeFileSync(path.join(OUT, 'tools', 'render-collapsible.result.json'), JSON.stringify(result, null, 2), 'utf8');
  console.log('errors', errs.length, errs.slice(0, 5));
  console.log('issues', issues.length); issues.forEach((x) => console.log(' -', x));
  await b.close();
  if (issues.length) process.exitCode = 1;
})();
