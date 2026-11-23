import React, { useEffect, useMemo, useState } from 'react';
import { Alert, Card, Space, Tag, Tooltip } from 'antd';
import {
  anchorTone,
  EvidenceAssessment,
  evidenceApi,
  levelTone,
} from '../../api/evidence';

/**
 * 证据等级 / 身份锚卡片（26 号文 §3 / §4.2）。
 *
 * <p><b>两个维度分两列</b>：等级回答"平台核实到哪一步"，锚回答"提交人是谁"。它们正交，
 * 合成一个分数/星级是明令禁止的（26 号文 §3）。</p>
 *
 * <p><b>文案全部来自后端</b>：`levelStatement` / `anchorStatement` / `nextLevelBlockerText` 直接渲染。
 * 本组件只做"哪个等级用哪种颜色"的映射，**不写任何一句对客文案**——写第二份就会分叉。</p>
 *
 * <p><b>"为什么不是上一档"逐行显示</b>：只显示当前档位，读者会问"为什么不是 E3"，
 * 于是有人自己去猜原因。这一列就是答案，且由后端给出（含"已是本平台可达上限"这类专用句）。</p>
 */
export default function EvidenceAnchorCard({
  requirementId,
  style,
}: {
  requirementId: number;
  style?: React.CSSProperties;
}) {
  const [rows, setRows] = useState<EvidenceAssessment[]>([]);
  const [failed, setFailed] = useState(false);

  useEffect(() => {
    let alive = true;
    setFailed(false);
    evidenceApi
      .of(requirementId)
      .then((resp: any) => {
        if (!alive) {
          return;
        }
        setRows(resp?.data?.data || []);
      })
      .catch(() => {
        if (alive) {
          setFailed(true);
        }
      });
    return () => {
      alive = false;
    };
  }, [requirementId]);

  const hasMismatch = useMemo(
    () => rows.some((r) => r.anchor === 'A0' && (r.reasonCodes || []).includes('AUTHOR_EMAIL_MISMATCH')),
    [rows],
  );

  if (failed) {
    return (
      <Card size="small" title="证据等级 / 身份锚" style={style}>
        <Alert
          type="info"
          showIcon
          message="证据等级暂不可查"
          description="读取失败（不是「没有证据」）。请刷新重试；若持续失败请查看浏览器网络面板。"
        />
      </Card>
    );
  }

  return (
    <Card
      size="small"
      title="证据等级 / 身份锚"
      style={style}
      extra={
        <Space size={8}>
          <Tooltip title="等级是「平台核实到哪一步」，不是质量评价；它不参与任何放行判定">
            <Tag>描述 · 非门禁</Tag>
          </Tooltip>
          {hasMismatch && <Tag color="red">存在「作者自述不一致」</Tag>}
        </Space>
      }
    >
      <div style={{ display: 'flex', flexDirection: 'column', gap: 8 }}>
        {rows.map((row) => (
          <div
            key={row.stage}
            style={{
              display: 'grid',
              gridTemplateColumns: '92px 108px 128px 1fr',
              gap: 10,
              alignItems: 'start',
              paddingBottom: 8,
              borderBottom: '1px solid #f0f0f0',
            }}
          >
            <div style={{ fontWeight: 600 }}>{stageLabel(row.stage)}</div>
            <div>
              <Tooltip title={row.levelStatement}>
                <Tag color={levelTone(row.level)}>{row.level}</Tag>
              </Tooltip>
              <div style={{ fontSize: 11, color: '#8c8c8c', lineHeight: 1.4 }}>{row.levelStatement}</div>
            </div>
            <div>
              <Tooltip title={row.anchorStatement}>
                <Tag color={anchorTone(row.anchor, (row.reasonCodes || []).includes('AUTHOR_EMAIL_MISMATCH'))}>
                  {row.anchor}
                </Tag>
              </Tooltip>
              <div style={{ fontSize: 11, color: '#8c8c8c', lineHeight: 1.4 }}>{row.anchorStatement}</div>
            </div>
            <div style={{ fontSize: 12, color: '#595959' }}>
              <span style={{ color: '#8c8c8c' }}>祖先关系：</span>
              {row.ancestryStatement}
              <div style={{ marginTop: 4 }}>
                <span style={{ color: '#8c8c8c' }}>为什么不是上一档：</span>
                {row.nextLevelBlockerText}
              </div>
              {/* 理由逐条来自后端：只显示"E2"等于没说。这里不做 icon/颜色，
                  等级与锚的色调已经表达过强弱，理由列只负责把话说清。 */}
              {row.reasons && row.reasons.length > 0 && (
                <div style={{ marginTop: 4, color: '#8c8c8c' }}>
                  <span>理由：</span>
                  <span style={{ color: '#595959' }}>{row.reasons.join('；')}</span>
                </div>
              )}
            </div>
          </div>
        ))}
      </div>
    </Card>
  );
}

const STAGE_LABELS: Record<string, string> = {
  REQUIREMENT_REVIEW: '① 需求评审',
  SPEC_GENERATE: '② 需规生成',
  SPEC_REVIEW: '③ 需规评审',
  FEATURE_STORY: '④ 特性故事',
  CODE_GEN_REVIEW: '⑤ 代码生成',
  UNIT_TEST_VERIFY: '⑥ 单测验证',
  API_CASE_TEST: '⑦ 接口测试',
  TEST_REPORT: '⑧ 测试报告',
};

function stageLabel(stage: string): string {
  return STAGE_LABELS[stage] || stage;
}

/**
 * ⑧ 报告页顶部的证据横幅。
 *
 * <p>只显示两项事实 + 一句"为什么不是上一档"，全部取自后端：一份报告"属于哪个提交"这件事
 * 平台核实到了哪一步，必须由平台说，不能由前端按状态猜。</p>
 */
export function EvidenceLevelBanner({ requirementId }: { requirementId: number }) {
  const [row, setRow] = useState<EvidenceAssessment | null>(null);

  useEffect(() => {
    let alive = true;
    evidenceApi
      .of(requirementId)
      .then((resp: any) => {
        const list: EvidenceAssessment[] = resp?.data?.data || [];
        if (alive) {
          setRow(list.find((r) => r.stage === 'TEST_REPORT') || null);
        }
      })
      .catch(() => {
        if (alive) {
          setRow(null);
        }
      });
    return () => {
      alive = false;
    };
  }, [requirementId]);

  if (!row) {
    return null;
  }
  return (
    <Alert
      type="info"
      showIcon
      style={{ marginBottom: 12 }}
      message={
        <Space size={8} wrap>
          <Tag color={levelTone(row.level)}>{row.level}</Tag>
          <span>{row.levelStatement}</span>
          <Tag color={anchorTone(row.anchor, (row.reasonCodes || []).includes('AUTHOR_EMAIL_MISMATCH'))}>
            {row.anchor}
          </Tag>
          <span>{row.anchorStatement}</span>
        </Space>
      }
      description={
        <div style={{ fontSize: 12 }}>
          <div>
            <span style={{ color: '#8c8c8c' }}>祖先关系：</span>
            {row.ancestryStatement}
          </div>
          <div>
            <span style={{ color: '#8c8c8c' }}>为什么不是上一档：</span>
            {row.nextLevelBlockerText}
          </div>
        </div>
      }
    />
  );
}
