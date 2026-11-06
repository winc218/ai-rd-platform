package com.bank.aird.service.claim;

import com.bank.aird.common.BusinessException;

import java.util.List;

/**
 * 认领门禁阻断异常（{@code ClaimGate} 抛出，对齐 07 §18.5）。
 *
 * <p>携带<b>未认领清单</b>（{@code repoId:mrUrl}），供前端「阶段⑥节点置灰」展示放行所需清单。</p>
 */
public class ClaimBlockedException extends BusinessException {

    private final List<String> unclaimed;

    public ClaimBlockedException(String message, List<String> unclaimed) {
        super(409, buildMessage(message, unclaimed));
        this.unclaimed = List.copyOf(unclaimed);
    }

    private static String buildMessage(String message, List<String> unclaimed) {
        if (unclaimed == null || unclaimed.isEmpty()) {
            return message;
        }
        return message + "（未认领：" + String.join("、", unclaimed) + "）";
    }

    /** 未认领清单（{@code repoId:mrUrl}）。 */
    public List<String> getUnclaimed() {
        return unclaimed;
    }
}
