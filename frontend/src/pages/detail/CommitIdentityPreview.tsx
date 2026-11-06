import React, { useCallback, useEffect, useState } from 'react';
import { Button, Card, Empty, Space, Tag, message } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { identityApi } from '../../api/identity';
import { LeaderSourceTag } from '../../components/LinkSourceTag';
import { usePermission } from '../../stores/auth';

/** 真的解析不出提交身份（牵头人三级皆空 / 身份未维护 / 域校验未过）。 */
const BLOCKING_TITLE_UNRESOLVED = '⛔ 提交身份解析失败 · 代码生成将阻断';

/** 身份已解析成功，仅个人凭据未绑定/失效 —— 说「解析失败」与提示正文自相矛盾。 */
const BLOCKING_TITLE_NOT_READY = '⛔ 提交身份未就绪 · 代码生成将阻断';

/**
 * 红色阻断标题：**解析失败**（真的取不到 author/email）与**未就绪**（身份已解析成功，
 * 但个人凭据缺失/失效）是两回事，不能一律写成「解析失败」。
 *
 * <p>取值来源：接口 {@code /api/identity/commit-preview} 的 {@code checkResult}，枚举全集见
 * 后端 {@code com.bank.aird.enums.IdentityCheckResult}：</p>
 * <ul>
 *   <li>{@code CREDENTIAL_MISSING}（凭据缺失）/ {@code CREDENTIAL_INVALID}（凭据失效）——
 *       由 {@code GitIdentityResolver#preview} 在 author/email <b>已解析成功</b>、仅路径判定
 *       fail-closed 时返回 ⇒ 「未就绪」；</li>
 *   <li>{@code NOT_MAINTAINED}（gitName/gitEmail 未维护或域校验未过）/ {@code MISMATCH} /
 *       {@code OK}（正常不会出现在 blocked 行）/ 缺失 —— 身份本身取不出来 ⇒ 「解析失败」。</li>
 * </ul>
 *
 * <p>多仓库混合时（既有凭据缺失、又有身份取不出）取「解析失败」：此时确实存在解析不出来的
 * 仓库，写「未就绪」会掩盖真实原因。只改标题文案，阻断判定（{@code blocked}）仍由后端决定。</p>
 *
 * @param blockedRepos 该需求被阻断的仓库行（含 {@code checkResult}）
 */
export function blockingTitleOf(blockedRepos: readonly BlockedRepoLike[]): string {
  if (blockedRepos.length === 0) {
    return BLOCKING_TITLE_UNRESOLVED;
  }
  return isAllCredentialBlocked(blockedRepos) ? BLOCKING_TITLE_NOT_READY : BLOCKING_TITLE_UNRESOLVED;
}

/** 阻断行最小结构：{@code /api/identity/commit-preview} 返回的 repos 元素子集。 */
export type BlockedRepoLike = { checkResult?: string | null };

/**
 * 是否<b>全部</b>阻断行都属于「个人凭据」问题（{@code CREDENTIAL_MISSING} / {@code CREDENTIAL_INVALID}）
 * —— 即 author/email 已解析成功、只差牵头人绑定 PAT/OAuth。
 *
 * <p>判定口径供<b>标题</b>与<b>引导句</b>共用，避免两处各写一份条件而漂移：
 * 同一份 {@code blockedRepos} 得出的「是否凭据类」只能有一个答案。</p>
 *
 * <p>空集合 / 含 {@code NOT_MAINTAINED}、{@code MISMATCH}、{@code null} 的混合集合均返回 false
 * —— 兜底指向「身份未维护」方向（先补身份，才有凭据可绑）。只有凭据类枚举<b>全部命中</b>才返回 true，
 * 从而杜绝「牵头人已就位、只是没绑凭据，却让人去指定牵头人」的反向错引导。</p>
 */
export function isAllCredentialBlocked(blockedRepos: readonly BlockedRepoLike[]): boolean {
  if (blockedRepos.length === 0) {
    return false;
  }
  return blockedRepos.every(
    (r) => r.checkResult === 'CREDENTIAL_MISSING' || r.checkResult === 'CREDENTIAL_INVALID',
  );
}

/**
 * 提交身份预览（对齐 08 增量 PRD §4L / §6.7C、07 增量架构 §16.2 / §21.2 接口 52，原型 V5.0）。
 *
 * <p>每仓库一行：仓库 → 牵头人姓名 + 邮箱 + 域名校验 → author/committer（姓名/邮箱/域名）+
 * 解析来源（故事级/仓库级/需求级）+ 阻断提示。</p>
 *
 * <p><b>缺陷 A（展示层）</b>：红色「⛔ 提交身份解析失败 · 代码生成将阻断」的本意是
 * 「你点『发起代码生成』时会被阻断」，因此只在<b>⑤ 尚未完成 / 还没有产物</b>时才成立。
 * 当 ⑤ 已完成（阶段节点 DONE 且已有产物）时，历史产物已经落库、流程已推进到后续阶段，
 * 再喊「将阻断」会让人误以为流程坏了 —— 此时降级为<b>中性灰字</b>说明
 * （不出现「阻断」字样、不用红色），见 {@code stageCompleted} 属性。</p>
 */
export default function CommitIdentityPreview({
  requirementId,
  style,
  stageCompleted = false,
}: {
  requirementId: number;
  style?: React.CSSProperties;
  /** ⑤ 已完成且已有产物：阻断警告降级为中性灰字说明（历史产物未记录提交身份）。 */
  stageCompleted?: boolean;
}) {
  const canPreview = usePermission('codegen:run');
  const [repos, setRepos] = useState<any[]>([]);
  const [loading, setLoading] = useState(false);

  const load = useCallback(async () => {
    setLoading(true);
    try {
      // 只读预览：silent=true 避免无权限时弹错（与交付设定页一致）
      const resp = await identityApi.commitIdentityPreview(requirementId, true);
      setRepos(resp.data.data?.repos || []);
    } catch {
      setRepos([]);
    } finally {
      setLoading(false);
    }
  }, [requirementId]);

  useEffect(() => {
    load();
  }, [load]);

  const blockedRepos = repos.filter((r) => r.blocked);
  /**
   * 红色「将阻断」警告是否成立：只在「⑤ 尚未完成 / 无产物」时成立。
   * ⑤ 已完成时历史产物已落库、流程已推进，警告降级为中性灰字（缺陷 A）。
   */
  const showBlockingAlert = blockedRepos.length > 0 && !stageCompleted;

  return (
    <Card
      size="small"
      className="ci-panel"
      style={style}
      title={
        <Space wrap>
          <span>提交身份预览（CommitIdentityPreview）· 本次代码生成将使用的提交身份</span>
          <Tag style={{ fontSize: 10 }}>故事级 STORY</Tag>
          <Tag style={{ fontSize: 10 }}>仓库级 REPO</Tag>
          <Tag style={{ fontSize: 10 }}>需求级 REQ</Tag>
        </Space>
      }
      extra={
        <Button size="small" icon={<ReloadOutlined />} loading={loading} disabled={!canPreview} onClick={load}>
          刷新提交身份
        </Button>
      }
    >
      <div className="alert-blue-note">
        <b>提交身份规则（决策A / PRD §4L.1）：</b>
        <b>author 与 committer 均为牵头人真实身份</b>（真实姓名 + 真实企业邮箱，取自{' '}
        <code>User.gitName</code>/<code>User.gitEmail</code>）；<b>绝不使用机器人账号</b>
        （<code>ai-bot@</code>/<code>noreply@</code> 一律禁止）。
        <br />
        <b>多仓库按仓库取牵头人（3 级取值 §4L.3）：</b>① 故事级 <code>STORY</code> → ② 仓库级{' '}
        <code>REPO</code> → ③ 需求级 <code>REQ</code>；<b>三级皆空 → 阻断</b>。
      </div>

      {showBlockingAlert && (
        <div className="block-box" style={{ marginBottom: 10 }}>
          <div style={{ fontWeight: 700, color: '#cf1322', marginBottom: 4 }}>{blockingTitleOf(blockedRepos)}</div>
          {blockedRepos.map((r) => (
            <div key={r.repoId} style={{ fontSize: 12.5 }}>
              • <b>{r.repoName}</b>：{r.blockReason || '该仓库未指定牵头人'}
            </div>
          ))}
        </div>
      )}

      {/* ⑤ 已完成：同样的信息降级为中性灰字（不出现「阻断」字样、不用红色） */}
      {blockedRepos.length > 0 && stageCompleted && (
        <div style={{ fontSize: 12.5, color: '#8a9bb0', lineHeight: 1.8, marginBottom: 10 }}>
          ⑤ 代码生成已完成：以下仓库的历史产物未记录提交身份快照
          （{blockedRepos.map((r) => r.repoName).join('、')}）。
          如需重新发起代码生成，请先为牵头人维护 Git 身份（gitName/gitEmail）并绑定个人凭据。
        </div>
      )}

      {repos.length === 0 ? (
        <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description="暂无涉及仓库" />
      ) : (
        repos.map((r) => (
          <div className={`ci-row ${r.blocked && !stageCompleted ? 'blocked' : ''}`} key={r.repoId}>
            <div className="ci-repo">
              {r.repoName}
              {r.repoKey && <span className="ci-key">{r.repoKey}</span>}
            </div>
            <span className="ci-arrow">→</span>
            {r.blocked ? (
              stageCompleted ? (
                <span style={{ fontSize: 12.5, color: '#8a9bb0' }}>
                  历史产物未记录提交身份 · {r.blockReason || '未指定牵头人（三级皆空）'}
                </span>
              ) : (
                <span className="ci-blocked-hint">⛔ {r.blockReason || '未指定牵头人（三级皆空）'}</span>
              )
            ) : (
              <>
                <div className="ci-leader">
                  牵头人：<b>{r.authorName || r.leaderName || '—'}</b>{' '}
                  <span className="ci-email">&lt;{r.authorEmail || '未维护'}&gt;</span>{' '}
                  {r.checkResult === 'OK' ? (
                    <Tag color="green" style={{ fontSize: 10 }}>✓ 域校验通过</Tag>
                  ) : r.checkResult ? (
                    <Tag color="red" style={{ fontSize: 10 }}>✗ 域校验未通过</Tag>
                  ) : null}
                  {r.domain && <Tag style={{ fontSize: 10 }}>{r.domain}</Tag>}
                </div>
                <div className="ci-author">
                  author=committer：<code>{r.authorName || r.leaderName}{r.authorEmail ? ` <${r.authorEmail}>` : ''}</code>
                </div>
                <div className="ci-meta">
                  <LeaderSourceTag source={r.leaderSource} />
                  {r.pathLabel && <Tag style={{ fontSize: 10 }}>{r.pathLabel}</Tag>}
                  {r.credentialBound ? <Tag color="green" style={{ fontSize: 10 }}>个人凭据已绑定</Tag> : <Tag color="orange" style={{ fontSize: 10 }}>未绑定个人凭据</Tag>}
                  {r.injectedByPlatform && <Tag color="blue" style={{ fontSize: 10 }}>平台注入</Tag>}
                </div>
              </>
            )}
          </div>
        ))
      )}
      {!canPreview && (
        <div style={{ fontSize: 12, color: '#c88a1a', marginTop: 8 }}>
          需权限点 codegen:run 方可刷新提交身份（当前仅只读展示缓存结果）。
        </div>
      )}
    </Card>
  );
}
