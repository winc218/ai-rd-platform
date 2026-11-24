package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.service.GitLabSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 回查时的<b>内容对账</b>（路径C 形态1 的价值所在，P3）。
 *
 * <h3>它补的是哪个洞</h3>
 * <p>原来的回查只回答"这条分支相对基线<b>有没有</b>差异"。它证明不了"你推的就是平台给你的那份"——
 * 人可以把平台的产物改两个字、删一个文件再提交，回查照样绿。等级体系那边（E2）也是同一个形状：
 * 「有变更」≠「是这份变更」。</p>
 *
 * <h3>三类结论，不许合并</h3>
 * <ul>
 *   <li><b>matched</b>：分支上的内容与落库的产物逐字节一致；</li>
 *   <li><b>mismatched</b>：路径在、但内容不一样（改一个字节、换行符不同都算）；</li>
 *   <li><b>missing</b>：分支上根本没有这个文件。</li>
 * </ul>
 * <p>"改了"和"没推"对人意味着不同动作：前者要他把改动退回去或说明原因，后者要他补推。
 * 合并成一句"内容不一致"等于把两条路都堵死。</p>
 *
 * <h3>两条边界</h3>
 * <ol>
 *   <li><b>没落库就不判</b>：V42 之前的任务没有产物的内容，这时"对账"无从谈起。
 *       {@link ContentCheck#applied()} 为 false，调用方保持原判定——不能因为"没素材"就把任务判失败；</li>
 *   <li><b>读不到 ≠ 不一致</b>：读取失败（5xx / 无凭据）时抛错，让上层走"没取得结论"，
 *       绝不落成 {@code mismatched}。把"查不了"写成"你改坏了"，会让人去改一份本来没问题的代码。</li>
 * </ol>
 */
@Service
public class GeneratedContentVerifier {

    private static final Logger log = LoggerFactory.getLogger(GeneratedContentVerifier.class);

    /** 理由里最多列几个路径（verify_reason 是 varchar(1000)，列全了会被截断成半句）。 */
    static final int MAX_PATHS_IN_REASON = 5;

    private final GeneratedFileStore fileStore;
    private final GitLabSyncService gitLabSyncService;

    public GeneratedContentVerifier(GeneratedFileStore fileStore, GitLabSyncService gitLabSyncService) {
        this.fileStore = fileStore;
        this.gitLabSyncService = gitLabSyncService;
    }

    /**
     * 对账结论。
     *
     * @param applied    是否真的比过（false = 该任务没有落库产物，调用方保持原判定）
     * @param matched    一致的路径
     * @param mismatched 内容不一致的路径
     * @param missing    分支上缺失的路径
     */
    public record ContentCheck(boolean applied, List<String> matched, List<String> mismatched,
                               List<String> missing) {

        /** 内容对账是否判失败（只有真的比过才算）。 */
        public boolean failed() {
            return applied && (!mismatched.isEmpty() || !missing.isEmpty());
        }

        /** 总数（含一致/不一致/缺失）。 */
        public int total() {
            return matched.size() + mismatched.size() + missing.size();
        }
    }

    /**
     * 逐文件对账。
     *
     * @param taskId      任务
     * @param repoId      仓库
     * @param commit      被验 commit（分支上这个提交的树）
     * @param actorUserId 操作人（读私有仓库要用他本人的凭据）
     * @return 结论（永不为 null）
     */
    public ContentCheck verify(Long taskId, Long repoId, String commit, Long actorUserId) {
        List<CodeGenFile> files = taskId == null ? List.of() : fileStore.listByTask(taskId);
        if (files.isEmpty() || repoId == null || commit == null || commit.isBlank()) {
            return new ContentCheck(false, List.of(), List.of(), List.of());
        }
        List<String> matched = new ArrayList<>();
        List<String> mismatched = new ArrayList<>();
        List<String> missing = new ArrayList<>();
        for (CodeGenFile file : files) {
            String path = file.getFilePath();
            String actual;
            try {
                actual = gitLabSyncService.getFileContent(repoId, commit, path, actorUserId);
            } catch (BusinessException e) {
                if (e.getCode() == 404) {
                    actual = null;
                } else {
                    // 读不到 ≠ 不一致：抛出去，让上层记「没取得结论」
                    throw new BusinessException(502, "内容对账失败（读取 " + path + " 时出错）：" + e.getMessage()
                            + "。本次无法判定提交内容是否与平台生成的一致。");
                }
            } catch (RuntimeException e) {
                throw new BusinessException(502, "内容对账失败（读取 " + path + " 时出错）：" + e.getMessage());
            }
            boolean isDelete = "delete".equalsIgnoreCase(file.getChangeHint());
            if (isDelete) {
                // 删除项：分支上应该已经没有它
                if (actual == null) {
                    matched.add(path);
                } else {
                    mismatched.add(path);
                }
                continue;
            }
            if (actual == null) {
                missing.add(path);
                continue;
            }
            String actualSha = GeneratedFileStore.sha256(actual);
            if (actualSha.equals(file.getSha256())) {
                matched.add(path);
            } else {
                mismatched.add(path);
            }
        }
        log.info("内容对账：taskId={} matched={} mismatched={} missing={}",
                taskId, matched.size(), mismatched.size(), missing.size());
        return new ContentCheck(true, matched, mismatched, missing);
    }

    /**
     * 失败理由（形如「提交内容与平台生成的不一致：3 个文件被改动（a、b、c）、1 个缺失（d）」）。
     *
     * @param check 结论
     * @return 人话理由
     */
    public static String failureReason(ContentCheck check) {
        List<String> parts = new ArrayList<>();
        if (!check.mismatched().isEmpty()) {
            parts.add(check.mismatched().size() + " 个文件被改动（" + brief(check.mismatched()) + "）");
        }
        if (!check.missing().isEmpty()) {
            parts.add(check.missing().size() + " 个缺失（" + brief(check.missing()) + "）");
        }
        return "提交内容与平台生成的不一致：" + String.join("、", parts) + "，回查失败";
    }

    /**
     * 通过理由。
     *
     * @param check 结论
     * @return 人话理由
     */
    public static String passReason(ContentCheck check) {
        return check.total() + " 个文件与平台生成内容一致";
    }

    /** 路径列表 → 简称（超过 {@value #MAX_PATHS_IN_REASON} 个就省略，避免理由被列宽截断成半句）。 */
    private static String brief(List<String> paths) {
        if (paths.size() <= MAX_PATHS_IN_REASON) {
            return String.join(", ", paths);
        }
        return String.join(", ", paths.subList(0, MAX_PATHS_IN_REASON))
                + " 等 " + paths.size() + " 个";
    }
}
