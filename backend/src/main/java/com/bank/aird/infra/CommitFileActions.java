package com.bank.aird.infra;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.Locale;
import java.util.Set;

/**
 * 把模型/SKILL 给出的 {@code changeType} 归一成 GitLab Commits API 的 {@code action}。
 *
 * <p><b>为什么需要这一层</b>：同一件事在这个系统里有三种叫法——平台内置输出 schema 用
 * {@code CREATE/MODIFY}，仓库索引的差异接口用 {@code ADDED/MODIFIED/DELETED}，
 * SKILL 正文与口语化输出用 {@code create/update/delete}。此前协调器把 action 硬编码成
 * {@code "create"}，模型明说「这是改动已有文件」时也按新建提交，上游必然拒绝
 * （{@code A file with this name already exists}）——而这种拒绝曾被静默吞掉，
 * 表现为「推送成功但仓库没变」。</p>
 *
 * <p><b>未知值为什么落 create</b>：两种猜测的失败方式不对等。
 * 猜 create 撞上已存在文件 → 上游明确拒绝，用户看得见；
 * 猜 modify 撞上不存在的文件 → 部分 GitLab 版本当新建处理，静默产生一个「本该报错」的提交。
 * 因此宁可「可见的失败」，不要「猜出来的成功」。</p>
 */
public final class CommitFileActions {

    private static final Logger log = LoggerFactory.getLogger(CommitFileActions.class);

    public static final String CREATE = "create";
    public static final String UPDATE = "update";
    public static final String DELETE = "delete";

    private static final Set<String> CREATE_ALIASES = Set.of("CREATE", "ADDED", "ADD", "NEW");
    private static final Set<String> UPDATE_ALIASES =
            Set.of("MODIFY", "MODIFIED", "UPDATE", "UPDATED", "UPSERT", "CHANGE", "CHANGED");
    private static final Set<String> DELETE_ALIASES = Set.of("DELETE", "DELETED", "REMOVED", "REMOVE", "RM");

    private CommitFileActions() {
    }

    /**
     * @param changeType 模型或 SKILL 给出的变化类型，可为 {@code null}/空白（模板产物就没有该字段）
     * @return {@code create} / {@code update} / {@code delete} 三者之一，永不返回 {@code null}
     */
    public static String actionOf(String changeType) {
        if (changeType == null || changeType.isBlank()) {
            // 缺字段是正常情况，不告警：模板产物、只给 content 的历史 Skill 版本都会走到这里
            return CREATE;
        }
        String normalized = changeType.trim().toUpperCase(Locale.ROOT);
        if (CREATE_ALIASES.contains(normalized)) {
            return CREATE;
        }
        if (UPDATE_ALIASES.contains(normalized)) {
            return UPDATE;
        }
        if (DELETE_ALIASES.contains(normalized)) {
            return DELETE;
        }
        // 打出具体值：否则「为什么按 create 提交」在日志里永远查不出来
        log.warn("无法识别的 changeType={}（已按 create 提交；若模型本意是改动已有文件，上游会明确拒绝）", changeType);
        return CREATE;
    }

    /** 是否是可识别的变化类型（供调用方决定要不要提示用户）。 */
    public static boolean isRecognized(String changeType) {
        if (changeType == null || changeType.isBlank()) {
            return true;
        }
        String normalized = changeType.trim().toUpperCase(Locale.ROOT);
        return CREATE_ALIASES.contains(normalized) || UPDATE_ALIASES.contains(normalized)
                || DELETE_ALIASES.contains(normalized);
    }
}
