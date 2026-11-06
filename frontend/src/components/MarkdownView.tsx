import React from 'react';

/** 极简 Markdown 渲染（标题/列表/表格/段落），用于需规与测试报告在线查看。 */
export function renderMarkdown(md: string): string {
  if (!md) return '';
  const esc = (s: string) =>
    s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
  const lines = md.split('\n');
  const out: string[] = [];
  let inList = false;
  let inTable = false;
  const closeBlocks = () => {
    if (inList) { out.push('</ul>'); inList = false; }
    if (inTable) { out.push('</table>'); inTable = false; }
  };
  for (const raw of lines) {
    const line = raw.trimEnd();
    const t = line.trim();
    if (t.startsWith('|') && t.endsWith('|')) {
      const cells = t.slice(1, -1).split('|').map((c) => c.trim());
      if (cells.every((c) => /^:?-{2,}:?$/.test(c))) continue; // 分隔行
      if (!inTable) { closeBlocks(); out.push('<table>'); inTable = true; }
      const tag = out.length <= 2 || !inTable ? 'td' : 'td';
      out.push('<tr>' + cells.map((c) => `<${tag}>${esc(c)}</${tag}>`).join('') + '</tr>');
      continue;
    }
    if (t.startsWith('### ')) { closeBlocks(); out.push(`<h3>${esc(t.slice(4))}</h3>`); continue; }
    if (t.startsWith('## ')) { closeBlocks(); out.push(`<h2>${esc(t.slice(3))}</h2>`); continue; }
    if (t.startsWith('# ')) { closeBlocks(); out.push(`<h1>${esc(t.slice(2))}</h1>`); continue; }
    if (/^(- |\d+\. )/.test(t)) {
      if (!inList) { closeBlocks(); out.push('<ul>'); inList = true; }
      out.push(`<li>${esc(t.replace(/^(- |\d+\. )/, ''))}</li>`);
      continue;
    }
    if (t === '') { closeBlocks(); continue; }
    closeBlocks();
    out.push(`<p>${esc(t)}</p>`);
  }
  closeBlocks();
  return out.join('');
}

export default function MarkdownView({ markdown }: { markdown: string }) {
  return (
    <div
      className="md-view"
      dangerouslySetInnerHTML={{ __html: renderMarkdown(markdown || '') }}
    />
  );
}
