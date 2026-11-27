package com.bank.aird.config;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * {@link AcceptanceConfig} 的启动期断言（设计 §11 T01 判据 4）。
 *
 * <p><b>判据是"容器起不来"，不是"方法抛异常"</b>：所以用
 * {@link ApplicationContextRunner} 真起一个只含本配置类的上下文，断言它有启动失败且失败原因
 * 指向具体那个键。若只 {@code assertThrows} 一次手工调用，证明不了 {@code @PostConstruct}
 * 真的挂在容器生命周期上（注解写错成普通方法、或类没被扫描到，都能让那种测试继续绿）。</p>
 *
 * <p><b>为什么这条值得让启动失败</b>：{@code basis-picker-limit=0} 不会让任何请求报错，
 * 它只会让依据选择器永远返回空列表——症状是"依据挂不上、也没有提示"，
 * 排障会从业务侧查起。宁可起不来（与 {@code InsightsConfig} 同一条裁决）。</p>
 */
class AcceptanceConfigTest {

    private final ApplicationContextRunner runner = new ApplicationContextRunner()
            .withUserConfiguration(AcceptanceConfig.class);

    @Test
    @DisplayName("默认值：门禁关闭 + 选择器上限 200，容器可正常启动")
    void defaultsStartUpFine() {
        runner.run(context -> {
            assertThat(context).hasNotFailed();
            AcceptanceConfig config = context.getBean(AcceptanceConfig.class);
            assertThat(config.isGateEnabled()).isFalse();
            assertThat(config.getBasisPickerLimit()).isEqualTo(200);
        });
    }

    @Test
    @DisplayName("basis-picker-limit=0 → 容器启动失败，且失败原因点名该键")
    void zeroPickerLimitFailsStartup() {
        runner.withPropertyValues("app.acceptance.basis-picker-limit=0")
                .run(context -> {
                    assertThat(context).hasFailed();
                    // 启动失败被 Spring 包了若干层（BeanCreationException → InvocationTargetException → 本异常），
                    // 所以断言要看根因：只看最外层的话，任何"初始化方法失败"都能让它绿。
                    Throwable root = context.getStartupFailure();
                    while (root != null && root.getCause() != null) {
                        root = root.getCause();
                    }
                    assertThat(root)
                            .isInstanceOf(IllegalStateException.class)
                            .hasMessageContaining("app.acceptance.basis-picker-limit");
                });
    }

    @Test
    @DisplayName("开关可通过配置打开（打开后 gateEnabled=true）")
    void gateCanBeEnabledByProperty() {
        runner.withPropertyValues("app.acceptance.gate.enabled=true")
                .run(context -> {
                    assertThat(context).hasNotFailed();
                    assertThat(context.getBean(AcceptanceConfig.class).isGateEnabled()).isTrue();
                });
    }
}
