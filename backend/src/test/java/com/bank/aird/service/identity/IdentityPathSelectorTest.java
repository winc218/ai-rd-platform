package com.bank.aird.service.identity;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.CodeGenConcurrencyConfig;
import com.bank.aird.enums.IdentityPath;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * IdentityPathSelector：A/B/C 路由；路径B 的双门禁（特例开关 + 授权留痕）正确阻断（不静默降级）。
 *
 * <p>纯单元测试（{@code CodeGenConcurrencyConfig} 具备字段默认值，无需 Spring）。</p>
 */
class IdentityPathSelectorTest {

    private IdentityPathSelector selector(IdentityPath configured, boolean allowSa) {
        return selector(configured, allowSa, null);
    }

    private IdentityPathSelector selector(IdentityPath configured, boolean allowSa, String authorizationRef) {
        CodeGenConcurrencyConfig cfg = new CodeGenConcurrencyConfig();
        cfg.setIdentityPath(configured);
        cfg.setAllowServiceAccountImpersonation(allowSa);
        cfg.setServiceAccountAuthorizationRef(authorizationRef);
        return new IdentityPathSelector(cfg);
    }

    @Test
    void autoWithCredentialChoosesPathA() {
        assertEquals(IdentityPath.AUTO_PATH_A, selector(IdentityPath.AUTO_PATH_A, false).selectPath(true));
    }

    @Test
    void autoNoCredentialNoAuthorizationChoosesPathC() {
        assertEquals(IdentityPath.FORCE_C, selector(IdentityPath.AUTO_PATH_A, false).selectPath(false),
                "无凭据且未获特例 → 兜底路径C（resolve() 将 fail-closed 阻断）");
    }

    @Test
    void autoNoCredentialWithAuthorizationChoosesPathB() {
        assertEquals(IdentityPath.FORCE_B, selector(IdentityPath.AUTO_PATH_A, true).selectPath(false),
                "无凭据且特例开关开启 → 候选路径B（仍须过「授权留痕」门禁）");
    }

    @Test
    void forcedPathsRespected() {
        assertEquals(IdentityPath.FORCE_C, selector(IdentityPath.FORCE_C, true).selectPath(true));
        assertEquals(IdentityPath.FORCE_B, selector(IdentityPath.FORCE_B, true).selectPath(true));
    }

    @Test
    void implementablePathsAreAAndBPathCNotImplemented() {
        IdentityPathSelector s = selector(IdentityPath.AUTO_PATH_A, false);
        assertTrue(s.isImplementable(IdentityPath.AUTO_PATH_A), "路径A 可实现（本人凭据 push）");
        assertTrue(s.isImplementable(IdentityPath.FORCE_B), "路径B 特例授权后可用（Commits API 实现）");
        assertFalse(s.isImplementable(IdentityPath.FORCE_C), "路径C 半自动未实现 → 不可实现（fail-closed）");
    }

    @Test
    void pathBRequiresBothSwitchAndAuthorizationRefThenAllowed() {
        // ① 开关关闭 → 阻断（提示特例授权）
        BusinessException e1 = assertThrows(BusinessException.class,
                () -> selector(IdentityPath.FORCE_B, false).assertImplementable(IdentityPath.FORCE_B));
        assertTrue(e1.getMessage().contains("特例授权"), "开关未开启 → 给出授权阻断提示");

        // ② 开关开启但无授权留痕 → 阻断（提示授权留痕）
        BusinessException e2 = assertThrows(BusinessException.class,
                () -> selector(IdentityPath.FORCE_B, true, null).assertImplementable(IdentityPath.FORCE_B));
        assertTrue(e2.getMessage().contains("授权留痕"), "缺授权留痕 → 明确阻断（不静默放行）");

        // ③ 开关开启且授权留痕非空 → 放行（授权门禁通过）
        assertDoesNotThrow(() -> selector(IdentityPath.FORCE_B, true,
                "授权人:安全委员会;授权时间:2026-01-01;范围:repoX")
                .assertImplementable(IdentityPath.FORCE_B), "双门禁满足 → 路径B 可用");
    }

    @Test
    void pathAAssertIsNoOp() {
        IdentityPathSelector s = selector(IdentityPath.AUTO_PATH_A, false);
        assertDoesNotThrow(() -> s.assertImplementable(IdentityPath.AUTO_PATH_A));
        // 路径C 的阻断由 resolve() 承担（selector.assertImplementable 对 C 为 no-op）
        assertDoesNotThrow(() -> s.assertImplementable(IdentityPath.FORCE_C));
    }

    @Test
    void serviceAccountAuthorizedReflectsBothConditions() {
        assertFalse(selector(IdentityPath.AUTO_PATH_A, false).hasServiceAccountAuthorization());
        assertFalse(selector(IdentityPath.AUTO_PATH_A, true, "  ").hasServiceAccountAuthorization());
        assertTrue(selector(IdentityPath.AUTO_PATH_A, true,
                "授权人:X;范围:Y").hasServiceAccountAuthorization());
    }
}
