import React from 'react';
import { Tag } from 'antd';

/** 仓库/索引/档案状态标签（严格对齐原型 V3.0 展示口径）。 */

const REPO_STATUS_COLOR: Record<string, string> = {
  ACTIVE: 'green',
  DISABLED: 'default',
  INDEXING: 'processing',
  INDEX_FAILED: 'red',
};

/** 仓库状态标签（RepoStatus）。 */
export function RepoStatusTag({ status, label }: { status?: string; label?: string }) {
  const text = label || { ACTIVE: '启用', DISABLED: '停用', INDEXING: '索引中', INDEX_FAILED: '索引失败' }[status || ''] || status || '-';
  return <Tag color={REPO_STATUS_COLOR[status || ''] || 'default'}>{text}</Tag>;
}

/**
 * 托管平台标签（RepoProvider：GITLAB / GITHUB）。
 *
 * <p><b>配色取舍</b>：GitLab 是存量默认平台，用中性 `default`；GitHub 用 `geekblue` 以示区分——
 * 两者不是「正常/异常」关系，不该用红绿表达。没有用橙色：`Tag color="orange"` 实测
 * 3.34:1 不过 AA（本项目 V1.2 已有先例）。</p>
 *
 * <p>文案<b>优先取后端 `providerLabel`</b>（与 typeLabel/statusLabel 同一约定），
 * 不在前端另起一套映射。</p>
 */
const REPO_PROVIDER_COLOR: Record<string, string> = {
  GITLAB: 'default',
  GITHUB: 'geekblue',
};

/** 托管平台标签（RepoProvider）。 */
export function RepoProviderTag({ provider, label }: { provider?: string; label?: string }) {
  if (!provider && !label) return null;
  const text = label || { GITLAB: 'GitLab', GITHUB: 'GitHub' }[provider || ''] || provider || '-';
  return <Tag color={REPO_PROVIDER_COLOR[provider || ''] || 'default'}>{text}</Tag>;
}

const REPO_TYPE_COLOR: Record<string, string> = {
  BACKEND: 'blue',
  FRONTEND: 'purple',
  BATCH: 'gold',
  OTHER: 'default',
};

/** 仓库类型标签（RepoType）。 */
export function RepoTypeTag({ type, label }: { type?: string; label?: string }) {
  const text = label || { BACKEND: '后端 BACKEND', FRONTEND: '前端 FRONTEND', BATCH: '批量 BATCH', OTHER: '其他 OTHER' }[type || ''] || type || '-';
  return <Tag color={REPO_TYPE_COLOR[type || ''] || 'default'}>{text}</Tag>;
}

const INDEX_STATUS_COLOR: Record<string, string> = {
  NOT_INDEXED: 'default',
  INDEXING: 'processing',
  INDEXED: 'green',
  SUCCESS: 'green',
  FAILED: 'red',
  INDEX_FAILED: 'red',
  STALE: 'orange',
};

/** 索引状态标签（IndexStatus）。 */
export function IndexStatusTag({ status, label }: { status?: string; label?: string }) {
  const text = label || status || '未索引';
  return <Tag color={INDEX_STATUS_COLOR[status || ''] || 'default'}>{text}</Tag>;
}

/** 检索模式标签（EmbeddingMode：VECTOR / KEYWORD）。 */
export function EmbeddingModeTag({ mode, label }: { mode?: string; label?: string }) {
  const vector = mode === 'VECTOR';
  return <Tag color={vector ? 'geekblue' : 'default'}>{label || (vector ? '向量检索 VECTOR' : '关键词降级 KEYWORD')}</Tag>;
}

/** 档案状态标签（DraftStatus / humanConfirmed）。 */
export function ProfileStatusTag({ status }: { status: string }) {
  if (status === 'CONFIRMED') return <Tag color="green">✓ 已确认</Tag>;
  if (status === 'DRAFT') return <Tag color="gold">AI 草拟待确认</Tag>;
  return <Tag color="default">未建立档案</Tag>;
}

/**
 * 牵头人 Git 身份维护状态标签。
 *
 * <p><b>参数为什么是必填的</b>：原来 `ok?: boolean`，undefined 会落到 else 分支，
 * 于是「不知道」被渲染成红色的「✗ 未维护 Git 身份（阻断代码生成）」——一个凭空指控。
 * 改成必填后，调用方必须自己拿到事实才能渲染。</p>
 *
 * <p><b>禁止硬编码</b>：曾经 `RepoDetail` 写过 `<GitVerifiedTag ok={true} />`，
 * 触发条件只是「这一行有 leaderId」。可 `RepoLeaderVO` 根本没有 git 维护状态的字段，
 * 那个绿色 ✓ 是前端凭空造出来的。凡是「平台核实过」的绿色，必须来自后端返回的事实，
 * 不能来自「这个字段非空所以应该是好的」这种推断——A1 口径栽的就是这个坑。</p>
 *
 * <p>注意本标签说的是「gitName/gitEmail 填了没有」（平台自己的数据），
 * 不是「这个人是谁」（那件事平台证明不了，见 {@code utils/identityClaim.ts}）。</p>
 *
 * <p><b>已被 {@code utils/leaderGitIdentity.ts} 取代（保留，不删）</b>：后端现在会返回
 * {@code RepoLeaderVO.git}（含 state/stateLabel/hint），{@code RepoDetail} 的「Git 身份」列
 * 统一走 {@code leaderGitIdentityOf()}，并按结论分四档（未维护/域不合法/未验证/已配置，
 * **已配置用中性灰而非绿色**——平台只校验配置，不验证提交人）。</p>
 *
 * <p><b>保留原因</b>：① 本组件只有两档（ok / 不 ok），表达不了「域不在白名单」「邮箱未验证」
 * 这两种需要不同下一步动作的状态，硬接回页面等于把四档压成两档，会把「域写错了」显示成
 * 「没维护」；② 它的必填签名本身就是纪律——删掉之后，下次缺数据的人会就地写回
 * {@code <GitVerifiedTag ok={true} />}。真要删，请先确认 {@code leaderGitIdentity} 已经覆盖
 * 所有调用场景（当前：无调用点）。</p>
 */
export function GitVerifiedTag({ ok }: { ok: boolean }) {
  return ok ? <Tag color="green">✓ Git 身份已维护</Tag> : <Tag color="red">✗ 未维护 Git 身份（阻断代码生成）</Tag>;
}
