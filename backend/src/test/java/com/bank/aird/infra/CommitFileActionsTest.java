package com.bank.aird.infra;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

/**
 * {@code changeType} → GitLab Commits API 的 {@code action} 映射。
 *
 * <p><b>要钉死的缺陷</b>：{@code PlatformGenCoordinator} 此前把 {@code action} 硬编码成
 * {@code "create"}，模型说「这是改动已有文件」也照样按「新建」提交——GitLab 会直接拒绝
 * （{@code A file with this name already exists}），而这个拒绝原先又被 {@code call()} 静默吞掉，
 * 用户看到的是「已推送成功」，仓库里却什么都没变。</p>
 *
 * <p><b>为什么映射要容忍多种写法</b>：{@code changeType} 会从三条互不相同的链路进入本方法——
 * 平台内置 schema 的 {@code CREATE/MODIFY}、GitLab/GitHub 差异接口的 {@code ADDED/MODIFIED/DELETED}、
 * 以及 SKILL 正文里口语化的 {@code create/update/delete}。把它们归一在这里，
 * 比让每个调用方各自翻译要可靠。</p>
 *
 * <p><b>为什么未知值落到 create 而不是 modify</b>：create 碰上已存在的文件会被上游明确拒绝
 * （可见的失败）；modify 碰上不存在的文件在某些 GitLab 版本上会被当成新建（静默的错误）。
 * 宁可见地失败，也要拒绝「猜出来的成功」。</p>
 */
class CommitFileActionsTest {

    @Test
    void platformSchemaSpellingsMapCorrectly() {
        assertEquals("create", CommitFileActions.actionOf("CREATE"));
        assertEquals("update", CommitFileActions.actionOf("MODIFY"));
    }

    @Test
    void skillAndDiffSpellingsMapCorrectly() {
        // SKILL 正文/口语写法
        assertEquals("create", CommitFileActions.actionOf("create"));
        assertEquals("update", CommitFileActions.actionOf("update"));
        assertEquals("delete", CommitFileActions.actionOf("delete"));
        // 仓库索引差异接口的写法
        assertEquals("create", CommitFileActions.actionOf("ADDED"));
        assertEquals("update", CommitFileActions.actionOf("MODIFIED"));
        assertEquals("delete", CommitFileActions.actionOf("DELETED"));
        // 其他常见变体
        assertEquals("create", CommitFileActions.actionOf("ADD"));
        assertEquals("update", CommitFileActions.actionOf("UPSERT"));
        assertEquals("delete", CommitFileActions.actionOf("REMOVED"));
        assertEquals("delete", CommitFileActions.actionOf("REMOVE"));
    }

    @Test
    void casingAndWhitespaceAreNormalized() {
        assertEquals("update", CommitFileActions.actionOf("  modify  "));
        assertEquals("update", CommitFileActions.actionOf("Modify"));
        assertEquals("delete", CommitFileActions.actionOf(" Delete "));
    }

    @Test
    void missingChangeTypeFallsBackToCreate() {
        assertEquals("create", CommitFileActions.actionOf(null), "缺字段是正常情况（模板产物就没有）");
        assertEquals("create", CommitFileActions.actionOf(""));
        assertEquals("create", CommitFileActions.actionOf("   "));
    }

    @Test
    void unknownChangeTypeFallsBackToCreateNotModify() {
        // 猜成 modify 会让「新建」变成「静默覆盖」；猜成 create 最坏也只是可见的「文件已存在」
        assertEquals("create", CommitFileActions.actionOf("RENAMED"));
        assertEquals("create", CommitFileActions.actionOf("WHATEVER"));
        assertEquals("create", CommitFileActions.actionOf("CREATE_OR_MODIFY"));
    }
}
