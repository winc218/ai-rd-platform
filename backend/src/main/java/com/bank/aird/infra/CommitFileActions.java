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

    /**
     * 带仓库索引的判定：模型说了就照做，没说就按索引推断，推不出来返回 {@code null}。
     *
     * <p><b>为什么需要这个重载而不是直接改 {@link #actionOf(String)}</b>：
     * {@code actionOf} 是「没有索引可用时」的旧入口，其它调用方还在用，它的语义
     * （未知值落 create）不能动。本方法只在<b>能拿到仓库索引</b>的地方使用。</p>
     *
     * <p><b>三类判据，不能混</b>：</p>
     * <ol>
     *   <li><b>模型说了 → 照做</b>，但先和索引对一遍：说 CREATE 却已存在、说 MODIFY/DELETE
     *       却不存在，都返回 {@code null}。那不是「模型没说」，是「模型说错了」，
     *       猜一个方向只是把错误推给上游去报，而且报得比这里晚。</li>
     *   <li><b>模型没说 → 按索引推断</b>：索引里有该路径就是 update，没有就是 create。</li>
     *   <li><b>推不出来 → {@code null}</b>，由调用方阻断。</li>
     * </ol>
     *
     * <p><b>{@code indexedPaths == null} 是「索引不可用」，不是「索引为空」</b>：
     * 索引为空是「这个仓库里确实没有这个文件」（可信事实，据此判 create）；
     * 索引不可用是「我们不知道仓库里有什么」（未知）。把未知当空，会在一批本该是
     * update 的文件上按 create 提交——上游全拒，或者在允许 upsert 的版本上静默产生重复文件。
     * 所以 {@code null} 时：<b>模型明确给了 changeType 仍照做</b>（照做不需要索引），
     * <b>但缺失时返回 {@code null}</b>。</p>
     *
     * @param changeType   模型/SKILL 给出的变化类型，可为 {@code null}/空白
     * @param filePath     文件路径（反斜杠会归一为斜杠后再查索引）
     * @param indexedPaths 仓库索引里的全部文件路径；{@code null} 表示索引不可用
     * @return {@code create} / {@code update} / {@code delete}，或 {@code null}（调用方必须阻断）
     */
    public static String actionOfOrInfer(String changeType, String filePath, Set<String> indexedPaths) {
        if (filePath == null || filePath.isBlank()) {
            return null;
        }
        String path = filePath.replace('\\', '/');
        boolean indexUsable = indexedPaths != null;
        boolean exists = indexUsable && indexedPaths.contains(path);

        if (changeType != null && !changeType.isBlank()) {
            String normalized = changeType.trim().toUpperCase(Locale.ROOT);
            if (CREATE_ALIASES.contains(normalized)) {
                // 索引不可用时无从对比，照做；能对比时「新建一个已存在的文件」必须拦
                return (indexUsable && exists) ? null : CREATE;
            }
            if (UPDATE_ALIASES.contains(normalized)) {
                return (indexUsable && !exists) ? null : UPDATE;
            }
            if (DELETE_ALIASES.contains(normalized)) {
                return (indexUsable && !exists) ? null : DELETE;
            }
            // 不可识别的值：不在这里猜，交给旧语义（落 create 并告警）
            return actionOf(changeType);
        }

        // 模型没说：只有索引可用且非空时才能推断
        if (!indexUsable || indexedPaths.isEmpty()) {
            return null;
        }
        return exists ? UPDATE : CREATE;
    }
}
