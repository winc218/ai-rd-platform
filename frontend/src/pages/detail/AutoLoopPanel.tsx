import React, { useEffect, useState } from 'react';
import {
  Alert, Button, Card, Collapse, Empty, Input, Modal, Space, Statistic, Tag, Tooltip, message,
} from 'antd';
import {
  CheckCircleFilled, CloseCircleFilled, FileTextOutlined,
  PlayCircleOutlined, StopOutlined, ThunderboltOutlined,
} from '@ant-design/icons';
import { requirementApi } from '../../api';
import { usePermission } from '../../stores/auth';
import type { DetailContext } from '../RequirementDetail';

const STAGE_LABELS: Record<string, string> = {
  CODE_GEN_REVIEW: '代码生成+评审',
  UNIT_TEST_VERIFY: '单测生成+验证',
  API_CASE_TEST: '接口案例生成+测试',
};

/** ⑤⑥⑦ 自闭环阶段：按故事分组 + 汇总 + 文件级结果（指标同行左右对齐）+ 阻断处置。 */
export default function AutoLoopPanel({ ctx, stage }: { ctx: DetailContext; stage: string }) {
  const { requirement, currentStage, reload } = ctx;
  const [data, setData] = useState<any>(null);
  const [expandedFile, setExpandedFile] = useState<number | null>(null);
  const [detail, setDetail] = useState<string>('');
  const canForcePass = usePermission('block:force-pass');
  const canRetry = usePermission('block:retry');
  const canTerminate = usePermission('block:terminate');
  const [forcePassOpen, setForcePassOpen] = useState(false);
  const [forceReason, setForceReason] = useState('');

  const load = async () => {
    try {
      const resp = await requirementApi.artifactResults(requirement.id, stage);
      setData(resp.data.data);
    } catch {
      setData(null);
    }
  };

  useEffect(() => {
    load();
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [requirement.id, stage, requirement.updatedAt]);

  const toggleFile = async (file: any) => {
    if (expandedFile === file.id) {
      setExpandedFile(null); // 同时只展开 1 个
      return;
    }
    setExpandedFile(file.id);
    const resp = await requirementApi.artifactDetail(file.id);
    setDetail(resp.data.data?.detailText || '（无明细）');
  };

  const blocked = currentStage?.status === 'BLOCKED';

  const metricsOf = (file: any) => {
    const m = file.metrics || {};
    if (stage === 'CODE_GEN_REVIEW') {
      return (
        <>
          <span>Blocker <b style={{ color: m.blocker ? '#cf1322' : '#3f8600' }}>{m.blocker ?? 0}</b></span>
          <span>Critical <b style={{ color: m.critical ? '#cf1322' : '#3f8600' }}>{m.critical ?? 0}</b></span>
          <span>Major {m.major ?? 0}</span>
          <span>Minor {m.minor ?? 0}</span>
          <span>评分 {m.score ?? '-'}</span>
        </>
      );
    }
    if (stage === 'UNIT_TEST_VERIFY') {
      return (
        <>
          <span>用例 {m.caseCount ?? '-'}</span>
          <span>行覆盖 <b style={{ color: (m.lineCoverage ?? 0) >= 90 ? '#3f8600' : '#cf1322' }}>{m.lineCoverage ?? '-'}%</b></span>
          <span>分支覆盖 <b style={{ color: (m.branchCoverage ?? 0) >= 100 ? '#3f8600' : '#cf1322' }}>{m.branchCoverage ?? '-'}%</b></span>
          <span>通过率 {m.passRate ?? '-'}%</span>
        </>
      );
    }
    return (
      <>
        <span>用例 {m.caseCount ?? '-'}</span>
        <span>接口覆盖 <b style={{ color: (m.apiCoverage ?? 0) >= 100 ? '#3f8600' : '#cf1322' }}>{m.apiCoverage ?? '-'}%</b></span>
        <span>通过率 {m.passRate ?? '-'}%</span>
      </>
    );
  };

  return (
    <div>
      {blocked && requirement.currentBlock && (
        <Alert
          type="error" showIcon style={{ marginBottom: 12 }}
          message={`自闭环已阻断：${requirement.currentBlock.reason || ''}`}
          description={`已自动修复重试 ${requirement.currentBlock.retryRounds} 轮（上限 ${requirement.currentBlock.maxRetryRounds}）仍未通过，等待人工处置。`}
          action={
            <Space direction="vertical">
              {canForcePass && (
                <Button size="small" icon={<ThunderboltOutlined />} onClick={() => setForcePassOpen(true)}>
                  放行（强制进入下一阶段）
                </Button>
              )}
              {canRetry && (
                <Button
                  size="small" icon={<PlayCircleOutlined />}
                  onClick={async () => {
                    await requirementApi.blockAction(requirement.id, 'RETRY');
                    message.success('已重置轮次，重新执行自闭环');
                    reload();
                  }}
                >
                  重试
                </Button>
              )}
              {canTerminate && (
                <Button
                  size="small" danger icon={<StopOutlined />}
                  onClick={() => Modal.confirm({
                    title: '终止该需求流程？',
                    content: '终止后需求进入终态，仅留痕可查。',
                    onOk: async () => {
                      await requirementApi.blockAction(requirement.id, 'TERMINATE');
                      message.success('已终止');
                      reload();
                    },
                  })}
                >
                  终止
                </Button>
              )}
              {!canForcePass && !canRetry && !canTerminate && (
                <Tooltip title="当前角色无阻断处置权限"><Tag>无处置权限</Tag></Tooltip>
              )}
            </Space>
          }
        />
      )}
      {!data || data.groups?.length === 0 ? (
        <Empty description={`${STAGE_LABELS[stage]}尚未执行（特性与用户故事确认后自动执行自闭环）`} />
      ) : (
        <>
          <Card size="small" style={{ marginBottom: 12 }}>
            <Space size="large">
              <Statistic title="阶段" value={STAGE_LABELS[stage]} />
              <Statistic title="达标故事" value={`${data.summary?.passedStories}/${data.summary?.totalStories}`} />
              <Statistic
                title="阶段结论"
                value={data.summary?.allPassed ? '全部达标' : '存在未达标'}
                valueStyle={{ color: data.summary?.allPassed ? '#3f8600' : '#cf1322' }}
              />
            </Space>
          </Card>
          <Collapse
            defaultActiveKey={data.groups.map((g: any) => String(g.userStoryId))}
            items={data.groups.map((g: any) => ({
              key: String(g.userStoryId),
              label: (
                <Space>
                  <span>{g.storyCode} {g.storyTitle}</span>
                  {g.storyPassed
                    ? <Tag color="green" icon={<CheckCircleFilled />}>达标</Tag>
                    : <Tag color="red" icon={<CloseCircleFilled />}>未达标</Tag>}
                </Space>
              ),
              children: (
                <div>
                  {g.files.map((f: any) => (
                    <div key={f.id}>
                      <div className="file-row" onClick={() => toggleFile(f)}>
                        <span className="fname">
                          <FileTextOutlined style={{ marginRight: 6 }} />
                          {f.fileName}
                          {f.passed
                            ? <CheckCircleFilled style={{ color: '#3f8600', marginLeft: 8 }} />
                            : <CloseCircleFilled style={{ color: '#cf1322', marginLeft: 8 }} />}
                        </span>
                        <span className="metrics">{metricsOf(f)}</span>
                      </div>
                      {expandedFile === f.id && (
                        <div className="file-detail">{detail}</div>
                      )}
                    </div>
                  ))}
                </div>
              ),
            }))}
          />
        </>
      )}
      <Modal
        title="阻断放行（必填放行原因）"
        open={forcePassOpen}
        onCancel={() => setForcePassOpen(false)}
        okText="确认放行"
        onOk={async () => {
          if (!forceReason.trim()) {
            message.warning('放行原因必填');
            return;
          }
          await requirementApi.blockAction(requirement.id, 'FORCE_PASS', forceReason);
          message.success('已放行，进入下一阶段');
          setForcePassOpen(false);
          reload();
        }}
      >
        <Input.TextArea
          rows={3} value={forceReason} onChange={(e) => setForceReason(e.target.value)}
          placeholder="请填写放行原因（将写入阻断处置留痕）"
        />
      </Modal>
    </div>
  );
}
