import React from 'react';
import { Tag } from 'antd';

/**
 * Skill 版本的能力清单展示（纯展示组件，容器/展示分离）。
 *
 * <p><b>为什么要有这一层</b>：`versionsOf` 返回的 `manifest` 是结构化数据
 * （`{ provides: ['断言引擎'], outputs: [{ name, type }] }`），直接丢进 `<pre>` 只会得到
 * 一段 JSON；而「这个 Skill 到底能干什么、要什么、产出什么」正是用户打开详情页的原因。
 * 所以在这里把它翻成人话分组，并且——**绝不把 `provides` / `outputs` 这类原始键名画到屏幕上**
 * （用户不关心 front-matter 的字段名，只关心能力名）。反例正是这个项目反复出现的
 * 「接口对了但页面只显示一行原始 JSON」。</p>
 *
 * <p><b>层级按「用户最先想知道什么」定</b>：提供能力 / 输出默认展开——这两块是
 * "上传后立刻看到吃什么、吐什么"的证据；依赖平台能力 / 输入默认折叠但标题带数量
 * （有需要才点开，不点也知道有几项）。</p>
 *
 * <p><b>刻意不渲染 `apiRange`</b>：平台当前没有对外版本号（PRD §六.1 已承认）。
 * 展示一个永不生效的字段，会让人以为平台支持跨版本装载——那是假的。
 * 解析层仍然兼容这个键（`normalizeManifest` 不丢它），只是不画出来。</p>
 *
 * <p><b>为什么用原生 {@code <details>} 而不是 antd Collapse</b>：Collapse 折叠时会把面板内容
 * 从 DOM 卸载，静态渲染下契约脚本就验不到条目文字（只能验标题），而"条目到底渲染出来没有"
 * 正是这一屏要守的东西；另外这里不需要动画与受控状态，多引一个组件没有收益。</p>
 *
 * <p><b>为什么"有没有清单"不按"对象是否为空"判</b>：内置 Skill 是种子直接播种的，
 * 其 frontMatterJson 里只有 name/stage/version 三个标量。按"非空对象 = 有清单"判，
 * 内置 Skill 会渲染出一个只有标题、没有任何内容的空面板，用户会以为页面坏了。
 * 所以判据是「4 个展示分组里有没有任何一项有值」，没有就按来源分两种口径说明。</p>
 *
 * 入参约定（见 `SkillService#versionsOf`）：`manifest` 是结构化字段（优先），
 * `frontMatter` 是历史 JSON 字符串（降级数据源）。解析失败一律落空态——
 * 不许白屏，也不许把 `[object Object]` 或裸 JSON 甩给用户。
 */

export interface SkillManifestViewProps {
  /** 结构化清单（后端 `manifest` 字段）；为空时回退解析 frontMatter。 */
  manifest?: Record<string, any> | null;
  /** 历史兼容位：后端 `frontMatter`（JSON 字符串）。解析失败按「没有清单」处理。 */
  frontMatter?: string | null;
  /** 是否内置 Skill —— 只影响空态文案（内置的是"自带"，不是"漏填"）。 */
  builtin?: boolean;
}

/** 默认展开的两组（一行 Tag，一眼看到吃什么吐什么）。 */
const OPEN_GROUPS: ReadonlyArray<{ key: string; label: string }> = [
  { key: 'provides', label: '提供能力' },
  { key: 'outputs', label: '输出' },
];

/** 默认折叠的两组（标题带数量）。 */
const FOLDED_GROUPS: ReadonlyArray<{ key: string; label: string }> = [
  { key: 'requires', label: '依赖平台能力' },
  { key: 'inputs', label: '输入' },
];

const EMPTY_BUILTIN = '未声明能力清单（内置 Skill 自带）';
// 只说事实，不许承诺动作：同 skillCode 重传必 409、平台也没有"新版本"接口，
// 写「重新上传可补齐」等于指一条走不通的路。
const EMPTY_UPLOADED = '未声明能力清单（早期上传，未登记）';

function isPlainObject(value: unknown): value is Record<string, unknown> {
  return typeof value === 'object' && value !== null && !Array.isArray(value);
}

/**
 * 把后端的历史 `frontMatter` 字符串解析成对象。
 *
 * @returns 解析成功且是对象时返回对象，其余（null/空串/坏 JSON/数组/标量）一律 null
 */
function safeParse(frontMatterJson?: string | null): Record<string, unknown> | null {
  if (typeof frontMatterJson !== 'string') {
    return null;
  }
  const trimmed = frontMatterJson.trim();
  if (trimmed === '' || trimmed[0] !== '{') {
    return null;
  }
  try {
    const parsed = JSON.parse(trimmed);
    return isPlainObject(parsed) ? parsed : null;
  } catch {
    return null;
  }
}

/**
 * 归一清单数据源：`manifest` 优先，缺失时降级解析 `frontMatter`。
 *
 * <p>纯函数，可单测、无副作用。三条硬约束：</p>
 * <ol>
 *   <li>永不为 null（返回空对象），调用方不必到处判空；</li>
 *   <li>永不含 `undefined`/`null` 值以外的东西被改成字符串（渲染层负责显示）；</li>
 *   <li>坏输入只可能得到空对象 —— 绝不把原串/JSON 文本透传给渲染层。</li>
 * </ol>
 *
 * @param manifest 结构化清单（后端 `manifest`）
 * @param frontMatterJson 历史 JSON 字符串（后端 `frontMatter`）
 * @returns 一定是对象的清单（可能为空对象）
 */
export function normalizeManifest(
  manifest?: Record<string, any> | null,
  frontMatterJson?: string | null,
): Record<string, unknown> {
  if (isPlainObject(manifest)) {
    return manifest as Record<string, unknown>;
  }
  return safeParse(frontMatterJson) ?? {};
}

/**
 * 把一个清单项翻成一句人话。
 *
 * @param item 字符串 / `{ name, type }` / 其它标量
 * @returns 可直接显示的文本（绝不为 null，避免渲染出 "undefined"）
 */
function toText(item: unknown): string {
  if (item === null || item === undefined) {
    return '';
  }
  if (typeof item === 'string') {
    return item.trim();
  }
  if (typeof item === 'number' || typeof item === 'boolean') {
    return String(item);
  }
  if (isPlainObject(item)) {
    const name = typeof item.name === 'string' ? item.name.trim() : '';
    const type = typeof item.type === 'string' ? item.type.trim() : '';
    if (name) {
      // 「test-report（markdown）」：名字是用户认得的，类型是补充信息
      return type ? `${name}（${type}）` : name;
    }
    const pairs = Object.entries(item)
      .filter(([, v]) => v !== null && v !== undefined && String(v).trim() !== '')
      .map(([k, v]) => `${k}=${String(v).trim()}`);
    return pairs.join(' · ');
  }
  return String(item);
}

/** 把任意形态的字段归一成「非空文本列表」（标量当单元素列表，对象当单元素）。 */
function toTextList(value: unknown): string[] {
  const raw: unknown[] = Array.isArray(value) ? value : value === null || value === undefined ? [] : [value];
  return raw.map(toText).filter((text) => text !== '');
}

/** 一行 Tag（提供能力 / 输出 / 折叠组内部共用）。 */
function TagRow({ groupKey, items }: { groupKey: string; items: string[] }): React.ReactElement {
  return (
    <div>
      {items.map((text, index) => (
        <Tag key={`${groupKey}-${index}`} style={{ marginBottom: 4, fontSize: 12 }}>
          {text}
        </Tag>
      ))}
    </div>
  );
}

/**
 * 渲染某个版本的清单。
 *
 * @param props.manifest 结构化清单
 * @param props.frontMatter 历史 JSON 字符串（manifest 缺失时的降级数据源）
 * @param props.builtin 是否内置 Skill（只影响空态文案）
 * @returns 分组展示；无任何清单内容时返回一行灰字提示
 */
export function SkillManifestView({ manifest, frontMatter, builtin }: SkillManifestViewProps): React.ReactElement {
  const source = normalizeManifest(manifest, frontMatter);

  const openGroups = OPEN_GROUPS.map((group) => ({ ...group, items: toTextList(source[group.key]) }))
    .filter((group) => group.items.length > 0);
  const foldedGroups = FOLDED_GROUPS.map((group) => ({ ...group, items: toTextList(source[group.key]) }))
    .filter((group) => group.items.length > 0);

  if (openGroups.length === 0 && foldedGroups.length === 0) {
    return (
      <div data-testid="skill-manifest" data-empty="true" style={{ fontSize: 12, color: '#8a9bb0', marginBottom: 8 }}>
        {builtin === true ? EMPTY_BUILTIN : EMPTY_UPLOADED}
      </div>
    );
  }

  return (
    <div data-testid="skill-manifest" data-empty="false" style={{ marginBottom: 8 }}>
      {openGroups.map((group) => (
        <div key={group.key} style={{ marginBottom: 6 }}>
          <div style={{ fontSize: 12, color: '#5b6b7f', marginBottom: 4 }}>{group.label}</div>
          <TagRow groupKey={group.key} items={group.items} />
        </div>
      ))}
      {foldedGroups.map((group) => (
        <details key={group.key} style={{ marginBottom: 6 }}>
          {/* 标题带数量：不点开也知道有几项 */}
          <summary style={{ fontSize: 12, color: '#5b6b7f', cursor: 'pointer' }}>
            {`${group.label} · ${group.items.length}`}
          </summary>
          <div style={{ marginTop: 4 }}>
            <TagRow groupKey={group.key} items={group.items} />
          </div>
        </details>
      ))}
    </div>
  );
}

export default SkillManifestView;
