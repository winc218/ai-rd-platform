import React, { useState } from 'react';
import { Button, Input, Modal, Space, Tag } from 'antd';
import { WarningFilled } from '@ant-design/icons';

/**
 * AI 解析级别标识 + 「⚠️ 需人工确认」标记 + 人工校验/补录入口（对齐 08 增量 PRD §26 与原型 V5.0 增量 D）。
 *
 * <p>内网模型不支持结构化 JSON / Function Calling，采用多级容错解析链
 * L1 直接解析 → L2 代码块 → L3 首尾截取 → L4 字段级正则 → L5 人工校验；
 * 命中 <b>L4 / L5</b> 时标记「⚠️ 需人工确认」并提供人工校验/补录入口（展示 AI 原文 + 修正字段）。</p>
 */

export interface ParseField {
  k: string;
  label: string;
  v: string;
  /** 低置信度字段（高亮，请重点核对）。 */
  low?: boolean;
}

export interface ParseQuality {
  level: 'L1' | 'L2' | 'L3' | 'L4' | 'L5';
  needHuman: boolean;
  label: string;
  chain: string;
  raw: string;
  fields?: ParseField[];
}

/** 解析质量预置（对齐原型 V5.0 PARSE_QUALITY）。 */
export const PARSE_PRESETS: Record<string, ParseQuality> = {
  spec_generate: {
    level: 'L4',
    needHuman: true,
    label: '需求规格说明书（②需规生成）',
    chain: 'L1 直接解析 → L2 代码块 → L3 首尾截取 → L4 字段级正则（命中）',
    raw:
      '{ 内网模型原始返回（非标准 JSON） }\n需求名称：企业网银跨境汇款功能优化需求 V4.0\n背景：提升跨境汇款办理效率（略）\n功能需求：报文格式转换、手续费试算\n（注：字段间缺少结构化分隔，由字段级正则回填，存在错位风险）',
    fields: [
      { k: 'reqName', label: '需求名称', v: '企业网银跨境汇款功能优化需求 V4.0', low: false },
      { k: 'background', label: '背景 / 目标', v: '提升跨境汇款办理效率，支持多币种报文转换与手续费试算', low: false },
      { k: 'funcReq', label: '功能需求（节选）', v: '报文格式转换 / 手续费试算 / 状态回执查询', low: true },
      { k: 'storyList', label: '用户故事（节选）', v: '作为跨境汇款客户，我希望在线发起汇款并实时查看状态', low: true },
    ],
  },
  feature_story: {
    level: 'L2',
    needHuman: false,
    label: '特性与用户故事（④特性与用户故事）',
    chain: 'L1 直接解析 → L2 代码块（命中）',
    raw: '```json\n{ "features": [...], "stories": [...] }\n```',
    fields: [
      { k: 'featCount', label: '特性数量', v: '2', low: false },
      { k: 'storyCount', label: '用户故事数量', v: '2', low: false },
      { k: 'acList', label: 'AC 清单（节选）', v: '支持报文转换成功；手续费试算准确', low: false },
    ],
  },
  api_case: {
    level: 'L5',
    needHuman: true,
    label: '接口测试案例（⑦接口案例生成+测试）',
    chain: 'L1~L4 均未命中 → L5 人工校验（命中）',
    raw:
      '（内网模型返回自由文本，无法自动结构化）\n用例1：POST /api/v1/remit/convert → 期望 HTTP 200\n用例2：手续费试算 → 期望数值正确\n（字段缺失或错位，需人工补录）',
    fields: [
      { k: 'collection', label: 'Postman Collection', v: '跨境汇款接口测试集合 v2.1', low: false },
      { k: 'caseCount', label: '用例数', v: '18', low: true },
      { k: 'assert', label: '断言（节选）', v: 'HTTP 200；报文格式转换结果字段正确', low: true },
    ],
  },
};

const LEVEL_COLOR: Record<string, string> = {
  L1: 'green',
  L2: 'green',
  L3: 'blue',
  L4: 'orange',
  L5: 'red',
};

/**
 * @param presetKey  预置解析质量键（spec_generate / feature_story / api_case）
 * @param quality    自定义解析质量（与 presetKey 二选一，quality 优先）
 * @param variant    'bar'（默认，含人工校验入口）| 'tag'（仅标签）
 * @param onConfirm  人工校验 / 补录确认回调（返回修正后的字段值）
 */
export default function ParseLevelTag({
  presetKey,
  quality,
  variant = 'bar',
  onConfirm,
}: {
  presetKey?: keyof typeof PARSE_PRESETS | string;
  quality?: ParseQuality;
  variant?: 'bar' | 'tag';
  onConfirm?: (values: Record<string, string>) => void;
}) {
  const q: ParseQuality | undefined =
    quality || (presetKey ? PARSE_PRESETS[presetKey] : undefined);
  const [open, setOpen] = useState(false);
  const [edited, setEdited] = useState<Record<string, string>>({});

  if (!q) return null;

  const warn = !!q.needHuman;
  const levelTag = (
    <span className={`parse-lv ${q.level}`}>解析级别 {q.level}</span>
  );

  if (variant === 'tag') {
    return (
      <Space size={4}>
        {levelTag}
        {warn && (
          <Tag color="orange" icon={<WarningFilled />} style={{ fontSize: 11 }}>
            需人工确认
          </Tag>
        )}
      </Space>
    );
  }

  const openModal = () => {
    const init: Record<string, string> = {};
    (q.fields || []).forEach((f) => {
      init[f.k] = f.v;
    });
    setEdited(init);
    setOpen(true);
  };

  return (
    <>
      <div className={`parse-bar ${warn ? 'warn' : 'ok'}`}>
        {levelTag}
        {warn ? <b>⚠️ 需人工确认</b> : <span>AI 解析正常</span>}
        <span className="parse-sub">
          {q.chain}（内网模型不支持结构化 JSON / Function Calling，采用多级容错解析链）
        </span>
        <span className="parse-ops">
          {warn && (
            <Button size="small" type="primary" onClick={openModal}>
              人工校验 / 补录
            </Button>
          )}
          <Button size="small" onClick={() => setOpen(true)}>
            解析详情
          </Button>
        </span>
      </div>

      <Modal
        title={`人工校验 / 补录 · ${q.label}（解析级别 ${q.level}）`}
        open={open}
        onCancel={() => setOpen(false)}
        width={760}
        footer={
          warn
            ? [
                <Button key="cancel" onClick={() => setOpen(false)}>
                  取消
                </Button>,
                <Button
                  key="hold"
                  onClick={() => {
                    setOpen(false);
                  }}
                >
                  标记待复核
                </Button>,
                <Button
                  key="ok"
                  type="primary"
                  onClick={() => {
                    onConfirm?.(edited);
                    setOpen(false);
                  }}
                >
                  确认补录并采用
                </Button>,
              ]
            : [
                <Button key="close" type="primary" onClick={() => setOpen(false)}>
                  关闭
                </Button>,
              ]
        }
      >
        {warn && (
          <div className="parse-warn-note">
            <b>⚠️ 需人工确认：</b>该产出由内网模型生成，解析链命中 <b>{q.level}</b>
            （{q.chain}），存在字段缺失或错位风险；请对照右侧「AI 原文」核对并修正
            <b>高亮字段</b>后确认补录。
          </div>
        )}
        <div style={{ display: 'grid', gridTemplateColumns: '1fr 1fr', gap: 16, marginTop: 8 }}>
          <div>
            <div className="parse-modal-title">
              字段校验 / 补录 <span className="parse-sub">（低置信度字段请重点核对）</span>
            </div>
            {(q.fields || []).length === 0 ? (
              <div className="parse-sub">暂无可校验字段</div>
            ) : (
              (q.fields || []).map((f) => (
                <div className="parse-field-row" key={f.k}>
                  <label>
                    {f.label}
                    {f.low && <span className="low-conf">低置信度</span>}
                  </label>
                  <Input
                    className={f.low ? 'field-low' : undefined}
                    value={edited[f.k] ?? f.v}
                    onChange={(e) => setEdited((s) => ({ ...s, [f.k]: e.target.value }))}
                  />
                </div>
              ))
            )}
          </div>
          <div>
            <div className="parse-modal-title">AI 原文（只读 · 解析链输入）</div>
            <pre className="parse-raw-box">{q.raw || '（无原文）'}</pre>
          </div>
        </div>
      </Modal>
    </>
  );
}
