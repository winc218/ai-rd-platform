package com.bank.aird.entity;

import jakarta.persistence.Column;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Field;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 实体层不许在背后推翻写入方的「不写 = 不知道」。
 *
 * <p><b>为什么需要这个类</b>：{@code AiRunRecorder:91} 写的是
 * {@code if (retried != null) row.setRetried(retried);}，注释明确说「绝不在这里硬写
 * Boolean.FALSE 冒充『我查过、确实没重试』」。但实体字段声明的是
 * {@code private Boolean retried = false;} —— 只要调用方不调 setter，值就是 {@code false}。
 * <b>写入方的诚实被实体层的默认值从背后推翻了</b>，而且没有任何一处代码看起来是错的。</p>
 *
 * <p>同一个形状还有 {@code degraded}。两处都是「注解说 NOT NULL、库说可空」的写错契约：
 * V29 已经把 {@code retried} 改成可空，实体的 {@code @Column(nullable = false)} 却还在。</p>
 *
 * <p>这三个断言都只看类声明，不跑 Spring：{@code ddl-auto: none} 意味着实体注解不会让启动失败，
 * 所以这段契约漂移在运行时是完全静默的，只能靠反射钉住。</p>
 */
class SkillExecutionLogNullableDefaultsTest {

    private static Field field(String name) {
        try {
            return SkillExecutionLog.class.getDeclaredField(name);
        } catch (NoSuchFieldException e) {
            throw new AssertionError("SkillExecutionLog 没有字段 " + name, e);
        }
    }

    @Test
    @DisplayName("E1 retried 字段不许有 = false 初始化（否则「没写」在内存里就是「没重试」）")
    void retriedHasNoPrimitiveDefault() throws Exception {
        Field f = field("retried");
        f.setAccessible(true);
        Object defaultValue = f.get(new SkillExecutionLog());
        assertNull(defaultValue,
                "retried 默认值是 " + defaultValue + "：调用方不写 setRetried 时它就自称「没重试过」，"
                        + "与 AiRunRecorder:91 的 if (retried != null) 直接矛盾");
    }

    @Test
    @DisplayName("E2 degraded 同形：不许 = false 初始化")
    void degradedHasNoPrimitiveDefault() throws Exception {
        Field f = field("degraded");
        f.setAccessible(true);
        assertNull(f.get(new SkillExecutionLog()),
                "degraded 默认值把「没写」伪装成「没降级」，与 retried 是同一个病");
    }

    @Test
    @DisplayName("E3 retried / degraded 的 @Column 不许写 nullable=false（V29 已把列改成可空）")
    void columnAnnotationMustNotClaimNotNull() {
        for (String name : new String[]{"retried", "degraded"}) {
            Column c = field(name).getAnnotation(Column.class);
            assertTrue(c != null, name + " 缺 @Column");
            assertTrue(c.nullable(),
                    name + " 的 @Column 仍写着 nullable=false，而 V29 已经把该列改成可空："
                            + "实体与库对同一件事说两套话，下一个人会照着注解写代码");
        }
    }

    @Test
    @DisplayName("E4 实体必须有 parseLevelState 字段，否则写进去的列没有读取方")
    void hasParseLevelStateField() {
        Field f = field("parseLevelState");
        assertTrue(f.getType() == String.class,
                "parseLevelState 必须是 String（APPLIED / NOT_APPLICABLE / UNKNOWN），实际=" + f.getType());
    }
}
