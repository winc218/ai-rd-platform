import React, { useEffect, useState } from 'react';
import {
  Alert, Button, Card, Col, Descriptions, List, Progress, Row, Space, Statistic, Tag, message,
} from 'antd';
import { DownloadOutlined, QuestionCircleOutlined } from '@ant-design/icons';
import { requirementApi } from '../../api';
import { DecisionTag } from '../../components/Common';
import ArtifactSignatureBar from '../../components/ArtifactSignatureBar';
import { SKILL_STAGES_OF_FLOW, useHumanConfirmFlag } from '../../hooks/useHumanConfirmFlag';
import { resolveHumanConfirm } from '../../utils/specPreReview';
import RichEditor from '../../components/RichEditor';
import { usePermission } from '../../stores/auth';
import type { DetailContext } from '../RequirementDetail';

/** ① 需求评审：AI 评审结果 + 人工评审富文本编辑 + 导出评审文档。 */
export default function ReviewPanel({ ctx }: { ctx: DetailContext }) {
  const { requirement, reload } = ctx;
  const [review, setReview] = useState<any>(null);
  const [html, setHtml] = useState('');
  const [saving, setSaving] = useState(false);
  const canExport = usePermission('review:export');

  useEffect(() => {
    requirementApi.review(requirement.id).then((resp) => {
      setReview(resp.data.data);
      setHtml(resp.data.data?.richContent || '');
    }).catch(() => setReview(null));
  }, [requirement.id, requirement.updatedAt]);

  // 解析链 L4/L5 的「需人工确认」标记（后端 /ai/executions 提供，产物 VO 不含该字段）
  const humanFlag = useHumanConfirmFlag(
    requirement.id,
    SKILL_STAGES_OF_FLOW.REQUIREMENT_REVIEW || [],
    ctx.dataEpoch,
  );

  if (!review) {
    return <Alert type="info" message="该需求暂无 AI 评审记录" />;
  }

  const dimensions = safeParse(review.dimensions) || [];

  return (
    <div>
      {/* v1.2 §0.2 第 2 条：产物签名条（真实五要素 / Mock 固定文案）
          + 解析链 L4/L5 的「需人工确认」标记（数据源 /ai/executions） */}
      <ArtifactSignatureBar
        signature={review.signature}
        aiMode={review.aiMode}
        needsHumanConfirm={resolveHumanConfirm(humanFlag.needsHumanConfirm)}
        parseLevel={humanFlag.parseLevel}
      />
      <Row gutter={16}>
        <Col span={8}>
          <Card size="small" title="AI 评审评分">
            <Statistic
              title="总分（三档结论：≥80 绿标 / 60~79 / <60）"
              value={review.score}
              suffix={<DecisionTag decision={review.decision} label={review.decisionLabel} />}
            />
            <Space size="large" style={{ marginTop: 12 }}>
              <Statistic title="P0 未闭环" value={review.p0OpenCount} valueStyle={{ color: '#cf1322' }} />
              <Statistic title="P1 未闭环" value={review.p1OpenCount} valueStyle={{ color: '#fa8c16' }} />
            </Space>
          </Card>
          <Card size="small" title="评分维度" style={{ marginTop: 12 }}>
            {dimensions.map((d: any) => (
              <div key={d.name} style={{ marginBottom: 10 }}>
                <div style={{ display: 'flex', justifyContent: 'space-between', fontSize: 13 }}>
                  <span>{d.name}</span><span>{d.score} 分</span>
                </div>
                <Progress percent={d.score} showInfo={false} size="small" />
                <div style={{ fontSize: 12, color: '#8a9bb0' }}>{d.comment}</div>
              </div>
            ))}
          </Card>
        </Col>
        <Col span={16}>
          <Card
            size="small"
            title="AI 评审意见"
            extra={canExport && (
              <Button
                size="small" icon={<DownloadOutlined />}
                onClick={() => window.open(`/api/v1/requirements/${requirement.id}/review/export?token=`, '_blank')
                  || downloadWithToken(requirement.id)}
              >
                导出评审文档
              </Button>
            )}
          >
            <p style={{ lineHeight: 1.9 }}>{review.reviewOpinion}</p>
            {review.p0Issues?.length > 0 && (
              <Alert type="error" style={{ marginBottom: 8 }} message="P0 未闭环问题"
                description={<ul style={{ margin: 0, paddingLeft: 18 }}>{review.p0Issues.map((i: string) => <li key={i}>{i}</li>)}</ul>} />
            )}
            {review.p1Issues?.length > 0 && (
              <Alert type="warning" style={{ marginBottom: 8 }} message="P1 未闭环问题"
                description={<ul style={{ margin: 0, paddingLeft: 18 }}>{review.p1Issues.map((i: string) => <li key={i}>{i}</li>)}</ul>} />
            )}
            <Descriptions column={1} size="small" bordered style={{ marginTop: 8 }}>
              <Descriptions.Item label="修改建议">
                {review.modificationSuggestions?.length
                  ? review.modificationSuggestions.map((s: string, i: number) => <div key={i}>{i + 1}. {s}</div>)
                  : '（无，已达绿标）'}
              </Descriptions.Item>
              <Descriptions.Item label={<Space><QuestionCircleOutlined />待澄清问题</Space>}>
                {review.clarificationQuestions?.length
                  ? review.clarificationQuestions.map((q: string, i: number) => <div key={i}>{i + 1}. {q}</div>)
                  : '（无）'}
              </Descriptions.Item>
            </Descriptions>
          </Card>
          <Card
            size="small" title="人工评审内容（富文本在线编辑）" style={{ marginTop: 12 }}
            extra={
              <Button
                type="primary" size="small" loading={saving}
                onClick={async () => {
                  setSaving(true);
                  try {
                    await requirementApi.saveReviewContent(requirement.id, html);
                    message.success('人工评审内容已保存');
                    reload();
                  } finally {
                    setSaving(false);
                  }
                }}
              >
                保存
              </Button>
            }
          >
            <RichEditor value={html} onChange={setHtml} placeholder="填写人工评审意见（将与 AI 评审意见一并导出）…" />
          </Card>
        </Col>
      </Row>
      {requirement.status === 'SUPPLEMENTING' && (
        <Alert
          style={{ marginTop: 12 }} type="warning" showIcon
          message="需求已被打回，请补充材料后重新提交"
          action={
            <Button size="small" type="primary" onClick={async () => {
              await requirementApi.resubmit(requirement.id);
              message.success('已重新提交，进入需求评审');
              reload();
            }}>
              补充完成，重新提交
            </Button>
          }
        />
      )}
    </div>
  );
}

function safeParse(json: string) {
  try {
    return typeof json === 'string' ? JSON.parse(json) : json;
  } catch {
    return null;
  }
}

/** 携带 JWT 下载（新窗口无法带 Authorization 头，改用 fetch+blob）。 */
async function downloadWithToken(id: number) {
  const resp = await fetch(`/api/v1/requirements/${id}/review/export`, {
    headers: { Authorization: `Bearer ${localStorage.getItem('aird_token')}` },
  });
  const blob = await resp.blob();
  const url = URL.createObjectURL(blob);
  const a = document.createElement('a');
  a.href = url;
  a.download = `review-${id}.html`;
  a.click();
  URL.revokeObjectURL(url);
}
