import React, { useEffect, useState } from 'react';
import {
  Alert, Button, Card, Collapse, Empty, Input, Modal, Space, Statistic, Tag, Tooltip, Upload, message,
} from 'antd';
import {
  CheckCircleFilled, CloseCircleFilled, FileTextOutlined,
  PlayCircleOutlined, StopOutlined, ThunderboltOutlined, UploadOutlined,
} from '@ant-design/icons';
import { requirementApi } from '../../api';
import { usePermission } from '../../stores/auth';
import type { DetailContext } from '../RequirementDetail';
import AutoLoopFreshness from './AutoLoopFreshness';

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
  /** 上传=jacoco/surefire 证据（⑥⑦），与 ⑧ 的 report:confirm 是两个权限点，故单独判。 */
  const canIngest = usePermission('report:ingest');
  const [forcePassOpen, setForcePassOpen] = useState(false);
  const [forceReason, setForceReason] = useState('');

  /** ⑥⑦ 才收外部报告：⑤ 代码生成没有「测试报告」这回事。 */
  const isReportStage = stage === 'UNIT_TEST_VERIFY' || stage === 'API_CASE_TEST';
  const [ingestOpen, setIngestOpen] = useState(false);
  const [commitInput, setCommitInput] = useState('');
  const [fileList, setFileList] = useState<any[]>([]);
  const [ingesting, setIngesting] = useState(false);
  /** 本阶段最近一次接收流水（含未验证/失败），用于把「收到过什么」摆在明面上。 */
  const [latestIngest, setLatestIngest] = useState<any>(null);

  const load = async () => {
    try {
      const resp = await requirementApi.artifactResults(requirement.id, stage);
      setData(resp.data.data);
    } catch {
      setData(null);
    }
    if (isReportStage) {
      try {
        const resp = await requirementApi.reportIngests(requirement.id);
        const mine = (resp.data.data || []).filter((x: any) => x.stage === stage);
        setLatestIngest(mine[0] || null);
      } catch {
        setLatestIngest(null);
      }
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

  const receiptText = (state: string) => {
    if (state === 'PASS') return { text: '接收成立', color: 'green' };
    if (state === 'FAIL') return { text: '报告成立 · 有用例失败', color: 'red' };
    return { text: '未验证（不判通过也不判失败）', color: 'orange' };
  };
  const ownershipText = (o: string) =>
    o === 'VERIFIED' ? '归属一致' : o === 'MISMATCH' ? '归属不符' : '无法校验归属';

  const submitIngest = async () => {
    if (fileList.length === 0) {
      message.warning('请选择报告文件（jacoco.xml / TEST-*.xml / build-info.json）');
      return;
    }
    setIngesting(true);
    try {
      const files = fileList.map((f) => f.originFileObj as File).filter(Boolean);
      const resp = await requirementApi.ingestReport(requirement.id, stage, commitInput.trim(), files);
      const d = resp.data.data || {};
      if (d.receiptState === 'NOT_VERIFIED') {
        message.warning(`报告已接收，但未验证：${d.note || ''}`);
      } else if (d.receiptState === 'FAIL') {
        message.warning(`报告已接收：有 ${d.failureCount ?? 0} 条用例失败`);
      } else {
        message.success('报告已接收，归属校验通过');
      }
      setIngestOpen(false);
      setFileList([]);
      setCommitInput('');
      await load();
    } catch (e: any) {
      message.error(e?.response?.data?.message || '上传失败');
    } finally {
      setIngesting(false);
    }
  };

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
      {isReportStage && (
        <Card
          size="small"
          style={{ marginBottom: 12 }}
          title="外部测试报告（平台不执行测试，只接收并解析）"
          extra={canIngest ? (
            <Button size="small" icon={<UploadOutlined />} onClick={() => setIngestOpen(true)}>
              上传 jacoco / junit
            </Button>
          ) : (
            <Tooltip title="当前角色无报告上传权限"><Tag>无上传权限</Tag></Tooltip>
          )}
        >
          {latestIngest ? (
            <Space direction="vertical" size={4} style={{ width: '100%' }}>
              <Space wrap>
                <Tag color={receiptText(latestIngest.receiptState).color}>
                  {receiptText(latestIngest.receiptState).text}
                </Tag>
                <Tag color={latestIngest.ownership === 'VERIFIED' ? 'green' : 'orange'}>
                  {ownershipText(latestIngest.ownership)}
                </Tag>
                <span>commit：{latestIngest.buildInfoCommit ? latestIngest.buildInfoCommit.slice(0, 7) : '—'}</span>
                <span>接收时间：{latestIngest.ingestedAt
                  ? new Date(latestIngest.ingestedAt).toLocaleString('zh-CN', { hour12: false }) : '—'}</span>
              </Space>
              <Space wrap>
                <span>行覆盖：{latestIngest.lineCoverage ?? '未采集'}{latestIngest.lineCoverage != null ? '%' : ''}</span>
                <span>分支覆盖：{latestIngest.branchCoverage ?? '未采集'}{latestIngest.branchCoverage != null ? '%' : ''}</span>
                <span>用例：{latestIngest.caseCount ?? '未采集'}</span>
                <span>通过率：{latestIngest.passRate ?? '未采集'}{latestIngest.passRate != null ? '%' : ''}</span>
              </Space>
              {/* note 是后端写给人看的一句话：为什么是这个结论。不显示它，用户只能看到状态标签猜原因。 */}
              <span style={{ color: '#8c8c8c' }}>{latestIngest.note}</span>
            </Space>
          ) : (
            <span style={{ color: '#8c8c8c' }}>
              尚未收到本阶段报告。没有报告时覆盖率显示「未采集」，门禁<b>不会</b>判为通过（报告缺失 ≠ 测试没通过）。
            </span>
          )}
        </Card>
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
            {/* 这行结论是"最近一次执行"的，不是"此刻这次"的。2026-11-29 真机上一条计划待确认、
                产物零行、分支都没建的任务，这里仍写着 7/7 全部达标——不标时间就是在替旧结果背书。 */}
            <AutoLoopFreshness lastUpdatedAt={data.summary?.lastUpdatedAt} />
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
        title="上传测试报告（jacoco / surefire 原始文件）"
        open={ingestOpen}
        onCancel={() => setIngestOpen(false)}
        okText="上传并解析"
        confirmLoading={ingesting}
        onOk={submitIngest}
        width={620}
      >
        <Space direction="vertical" size={10} style={{ width: '100%' }}>
          <Alert
            type="info"
            showIcon
            message="需要哪些文件"
            description={<>jacoco.xml（覆盖率）、TEST-*.xml 或 junit.xml（用例结果）、<b>build-info.json（必传，含 commitSha）</b>。
              平台按 build-info 的 commit 校验归属：对不上就记「未验证」，不会拿它放行。</>}
          />
          <Input
            placeholder="被验 commit（可选；留空则取平台记录的最近一次提交）"
            value={commitInput}
            onChange={(e) => setCommitInput(e.target.value)}
          />
          <Upload.Dragger
            multiple
            beforeUpload={() => false}
            fileList={fileList as any}
            onChange={({ fileList: fl }) => setFileList(fl as any)}
          >
            <p className="ant-upload-drag-icon"><UploadOutlined /></p>
            <p className="ant-upload-text">点击或拖拽文件到此处</p>
            <p className="ant-upload-hint">单文件 ≤ 20MB，总 ≤ 50MB；只受理 XML 与 build-info.json</p>
          </Upload.Dragger>
        </Space>
      </Modal>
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
