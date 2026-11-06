<!DOCTYPE html>
<html lang="zh-CN">
<head>
<meta charset="UTF-8">
<title>投产清单 - ${planName}</title>
<style>
  body{font-family:'Microsoft YaHei','PingFang SC',sans-serif;max-width:1080px;margin:0 auto;padding:32px 24px;color:#1f2d3d;background:#fafbfc}
  .header{border-bottom:3px solid #1b4a8b;padding-bottom:16px;margin-bottom:24px}
  .header h1{font-size:24px;margin:0 0 8px;color:#0d2b45}
  .header .meta{color:#5d7894;font-size:13px}
  .header .meta span{margin-right:20px}
  .version-badge{display:inline-block;background:#1b4a8b;color:#fff;font-size:12px;padding:2px 10px;border-radius:10px;margin-left:10px;vertical-align:middle}
  .summary{display:flex;gap:16px;margin-bottom:24px}
  .stat{flex:1;background:#fff;border:1px solid #e4e9f0;border-radius:8px;padding:14px 18px;text-align:center}
  .stat .num{font-size:26px;font-weight:700;color:#1b4a8b}
  .stat .label{font-size:13px;color:#5d7894;margin-top:4px}
  .req-block{background:#fff;border:1px solid #e4e9f0;border-radius:8px;margin-bottom:20px;overflow:hidden}
  .req-title{background:#0d2b45;color:#fff;padding:10px 18px;font-size:15px;font-weight:600;white-space:nowrap}
  .feature-block{margin:14px 18px;border:1px solid #e4e9f0;border-radius:6px}
  .feature-title{background:#eef3fa;padding:8px 14px;font-size:14px;font-weight:600;color:#1b4a8b;white-space:nowrap;display:flex;justify-content:space-between}
  .feature-title .leader{font-weight:400;color:#5d7894;font-size:12px}
  table{width:100%;border-collapse:collapse}
  td,th{padding:8px 14px;font-size:13px;border-bottom:1px solid #f0f3f8;text-align:left;white-space:nowrap}
  th{background:#f7f9fc;color:#5d7894;font-weight:600}
  tr:last-child td{border-bottom:none}
  .footer{margin-top:32px;padding-top:16px;border-top:1px solid #e4e9f0;color:#8a9bb0;font-size:12px;text-align:center}
</style>
</head>
<body>
<div class="header">
  <h1>投产清单<span class="version-badge"><#if business>业务确认版<#else>开发确认版</#if></span></h1>
  <div class="meta">
    <span>投产计划：${planName}</span>
    <span>计划编号：${releaseCode}</span>
    <span>投产日期：${releaseDate}</span>
    <span>计划状态：${statusLabel}</span>
  </div>
</div>

<div class="summary">
  <div class="stat"><div class="num">${reqCount}</div><div class="label">需求数</div></div>
  <div class="stat"><div class="num">${featureCount}</div><div class="label">${featureLabel}数</div></div>
  <#if !business>
  <div class="stat"><div class="num">${storyCount}</div><div class="label">用户故事数</div></div>
  <div class="stat"><div class="num">${storyPointSum}</div><div class="label">故事点合计</div></div>
  </#if>
</div>

<#list tree as req>
<div class="req-block">
  <div class="req-title">${req.itemName}</div>
  <#list req.children as feature>
  <div class="feature-block">
    <div class="feature-title">
      <span>${feature.itemName}</span>
      <span class="leader">${featureLabel}牵头人：${(feature.leaderName)!'未指派'}</span>
    </div>
    <table>
      <thead><tr><th style="width:70%">用户故事</th><th>指派人</th></tr></thead>
      <tbody>
      <#list feature.children as story>
        <tr><td>${story.itemName}</td><td>${(story.leaderName)!'未指派'}</td></tr>
      </#list>
      </tbody>
    </table>
  </div>
  </#list>
</div>
</#list>

<div class="footer">本清单由「需求端到端 AI 研发交付平台」自动生成 · ${releaseCode} · 请核对后确认</div>
</body>
</html>
