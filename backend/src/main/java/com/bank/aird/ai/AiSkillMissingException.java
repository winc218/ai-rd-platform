package com.bank.aird.ai;

import com.bank.aird.common.BusinessException;

/**
 * 阶段没有可用的 Skill（无默认 Skill / 无启用版本 / 无 prompt 模板）→ HTTP 409。
 *
 * <p>按方案 §5.2：<b>不用常量兜底 prompt</b>。缺失即明确报错，避免"看起来跑了真实模型，
 * 实际用的是代码里写死的文案"。</p>
 */
public class AiSkillMissingException extends BusinessException {

    public AiSkillMissingException(String message) {
        super(409, message);
    }
}
