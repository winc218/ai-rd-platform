import React from 'react';

export type CodeGenModeValue = 'PLATFORM' | 'LOCAL';

/**
 * 代码生成模式选择（二选一，用户显式选择，平台不预判、无默认预选）。
 *
 * <p>对齐原型 V5.0「模式选择卡」与 08 增量 PRD §6.4：模式A 平台自动生成（PLATFORM）/
 * 模式B 本地 Agent 生成（LOCAL）。</p>
 */
export default function ModeRadios({
  value,
  onChange,
  disabled,
}: {
  value?: CodeGenModeValue | null;
  onChange?: (mode: CodeGenModeValue) => void;
  disabled?: boolean;
}) {
  const card = (mode: CodeGenModeValue, badge: string, icon: string, title: string, enumText: string, desc: string, flow: React.ReactNode) => {
    const selected = value === mode;
    const cls = `mode-card ${mode === 'PLATFORM' ? 'A' : 'B'}${selected ? ' selected' : ''}`;
    return (
      <div
        className={cls}
        onClick={() => {
          if (!disabled) onChange?.(mode);
        }}
        style={{ cursor: disabled ? 'not-allowed' : 'pointer', opacity: disabled ? 0.65 : 1 }}
      >
        <div className="mc-badge">{badge}</div>
        <div className="mc-t">
          <span className="mc-ic">{icon}</span>
          {title} <span className="mc-enum">{enumText}</span>
        </div>
        <div className="mc-d">{desc}</div>
        <div className="mc-flow">{flow}</div>
      </div>
    );
  };

  return (
    <div className="mode-grid">
      {card(
        'PLATFORM',
        '模式A',
        'A',
        '平台自动生成',
        'CodeGenMode.PLATFORM',
        '由平台在容器内自动生成并推送 GitLab 分支、创建 MR；但提交的是占位模板（类骨架，无业务逻辑），不是 AI 生成的业务代码。',
        <>流程：容器内自动生成 → 推 GitLab 独立分支 <code>feature/REQ-{'{planCode}'}-{'{seq}'}</code> → 自动建 MR → 进⑥代码评审（<b>全自动自闭环，无人工确认环节</b>）</>,
      )}
      {card(
        'LOCAL',
        '模式B',
        'B',
        '本地 Agent 生成',
        'CodeGenMode.LOCAL',
        '平台将阻断流程，您需在本地生成代码并推送分支，完成后回来确认。',
        <>流程：阻断 → 登记分支 → 手动确认 → <b>GitLab 回查核验</b> → 放行（<b>唯一放行依据 = 回查通过</b>）</>,
      )}
    </div>
  );
}
