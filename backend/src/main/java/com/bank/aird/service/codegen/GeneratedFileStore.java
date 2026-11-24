package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.infra.CommitFileActions;
import com.bank.aird.repository.CodeGenFileRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 生成产物落库（V42）。<b>写入点只有一个：生成成功之后、任何外部调用之前。</b>
 *
 * <h3>为什么必须在 push 之前写</h3>
 * <p>路径C（半自动）的核心是「平台生成 → 人在本地提交」。人在本地要能提交，内容就必须先成为
 * 库里的事实；而 push 是一次会失败的外部调用（路径C 下它根本不该发生）。写在 push 之后，
 * 失败路径就永远没有素材——而那正是最需要素材的路径。</p>
 *
 * <h3>为什么必须独立事务（REQUIRES_NEW）——这是目的，不是副作用</h3>
 * <p>{@code CrossRepoCoordinator.submitCrossRepo} 带 {@code @Transactional}，并在同一个线程里
 * 直接调用 {@code PlatformGenCoordinator.run(...)}。于是本方法默认的 {@code REQUIRED} 会<b>加入外层事务</b>：
 * ④ 身份解析在路径C 下抛 {@code IdentityUnresolvedException} → 外层回滚 → <b>产物行一起消失</b>。
 * 结果就是「路径C（唯一需要补丁包的那条路径）在统一提交入口下，库里是空的」，导出端点无米下锅。</p>
 *
 * <p>同一处处境在 {@code PlatformGenCoordinator.markTaskFailed} / 发起留痕
 * {@code auditLogService.logRequiresNew} 上已经各自被写死过一次，理由一模一样：<b>用户要看到的事实
 * 不能长在别人会回滚的事务里</b>。产物落库没有理由例外——「路径C 被阻断之后，产物必须还在」正是
 * 这条传播级别的<b>目的</b>。</p>
 *
 * <p>注意由此带来的一个已知形态：在统一提交入口下外层回滚时，任务行本身也会回滚（它是在外层事务里
 * 写的），于是产物行会指向一个不存在的 task_id。V42 因此<b>不建外键</b>——建了这条路根本写不进去。
 * 产物是路径C 的唯一事实来源，宁可留一条"孤儿"产物，也不要留一片空白。</p>
 *
 * <h3>为什么写入即整任务替换</h3>
 * <p>重试/重新生成表达的是"这一版产物"，不是历史累积。追加会让导出包同时带上两份同名文件，
 * 而人只会看到最后被 {@code git apply} 进去的那份——两份都不报错，错的是结果。</p>
 *
 * <h3>change_hint 记的是"模型说的"，不是"平台后来推断的"</h3>
 * <p>这里只做 {@link CommitFileActions#actionOf}（按模型声明的变化类型），<b>不</b>做索引推断——
 * 推断发生在提交那一刻，且需要仓库索引，会把"生成成功"耦合到"索引可用"。真正的
 * 「新增还是修改」在导出补丁包时由<b>基线上有没有这个文件</b>决定（那才是权威信号）。</p>
 *
 * <h3>二进制：明确拒绝，不静默跳过</h3>
 * <p>内容看起来像二进制时，<b>照实落一行</b> {@code change_hint=BINARY_UNSUPPORTED}、
 * {@code content=null}，而不是跳过。跳过会让导出包少一个文件却完全看不出来——
 * 那才是最坏的一种"成功"。</p>
 *
 * <p><b>导出时怎么处理这种行（口径以 PatchBundleService 为准）</b>：不是"把这个文件从包里挑掉"，
 * 而是<b>整包拒绝导出</b>并点名路径。因为补丁包是一个整体：少一个文件的包 {@code git apply} 完
 * 就是一棵缺文件的树，而回查（P3）随后会判"缺失"——那时人已经把 commit 推上去了。</p>
 */
@Service
public class GeneratedFileStore {

    private static final Logger log = LoggerFactory.getLogger(GeneratedFileStore.class);

    /** 二进制标记。18 个字符——列宽是 VARCHAR(24)，见 V42 里的说明。 */
    public static final String BINARY_UNSUPPORTED = "BINARY_UNSUPPORTED";

    private final CodeGenFileRepository repository;
    private final IdGenerator idGenerator;

    public GeneratedFileStore(CodeGenFileRepository repository, IdGenerator idGenerator) {
        this.repository = repository;
        this.idGenerator = idGenerator;
    }

    /**
     * 覆盖式保存某任务的产物。
     *
     * <p><b>REQUIRES_NEW 不是优化，是语义</b>：调用方（{@code CrossRepoCoordinator.submitCrossRepo}）
     * 可能带着一个即将因身份阻断而回滚的事务，而路径C 的全部价值就在于「阻断之后产物还在」。
     * 详见类注释里那一节。</p>
     *
     * @param taskId    任务
     * @param artifacts 本次生成的全部产物（{@code null}/空 → 清空该任务的旧产物并返回 0）
     * @return 实际落库的行数
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public int saveForTask(Long taskId, List<PlatformGenCoordinator.GenArtifact> artifacts) {
        if (taskId == null) {
            throw new IllegalArgumentException("taskId 不能为空");
        }
        // 先删后插：重试/重新生成必须覆盖，不能与上一版并存。
        // flush 不能省：Hibernate 的动作排序不保证 delete 在 insert 之前，不 flush 时
        // 同名路径的 insert 会先发出去，撞上 (task_id, file_path) 唯一约束——
        // 报错是 DataIntegrityViolation，看起来像"并发写"，实际是排序问题。
        repository.deleteByTaskId(taskId);
        repository.flush();
        if (artifacts == null || artifacts.isEmpty()) {
            return 0;
        }
        Instant now = Instant.now();
        List<CodeGenFile> rows = new ArrayList<>(artifacts.size());
        for (PlatformGenCoordinator.GenArtifact artifact : artifacts) {
            String path = artifact.filePath();
            if (path == null || path.isBlank()) {
                // 路径在生成阶段已判过一次；走到这里说明上游改了契约，宁可少一行也不写空路径
                log.warn("产物路径为空，跳过落库：taskId={} className={}", taskId, artifact.className());
                continue;
            }
            String content = artifact.content();
            if (looksBinary(content)) {
                log.warn("产物疑似二进制，拒绝保存内容（导出补丁包时整包拒绝并点名路径）：taskId={} path={}",
                        taskId, path);
                rows.add(row(taskId, path, null, BINARY_UNSUPPORTED, now));
                continue;
            }
            rows.add(row(taskId, path, content, CommitFileActions.actionOf(artifact.changeType()), now));
        }
        repository.saveAll(rows);
        log.info("生成产物已落库：taskId={} files={}（其中二进制 {}）", taskId, rows.size(),
                rows.stream().filter(r -> BINARY_UNSUPPORTED.equals(r.getChangeHint())).count());
        return rows.size();
    }

    /**
     * 某任务的产物（按路径排序）。
     *
     * @param taskId 任务
     * @return 产物列表（空列表表示"这次生成没有产出"或"V42 之前的老任务"）
     */
    public List<CodeGenFile> listByTask(Long taskId) {
        return repository.findByTaskIdOrderByFilePathAsc(taskId);
    }

    /**
     * 某任务有多少条产物（用于"这个任务能否导出补丁包"，见 {@code PatchBundleService.hasArtifacts}）。
     *
     * @param taskId 任务
     * @return 行数；{@code null} → 0
     */
    public long countByTask(Long taskId) {
        return taskId == null ? 0L : repository.countByTaskId(taskId);
    }

    // ---------- 内部 ----------

    private CodeGenFile row(Long taskId, String path, String content, String hint, Instant now) {
        CodeGenFile row = new CodeGenFile();
        row.setId(idGenerator.nextId());
        row.setTaskId(taskId);
        row.setFilePath(path);
        row.setContent(content);
        row.setSha256(content == null ? null : sha256(content));
        row.setChangeHint(hint);
        row.setCreatedAt(now);
        return row;
    }

    /** 内容的 SHA-256（小写十六进制）——与提交链路、对账链路同一口径。 */
    public static String sha256(String content) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(content.getBytes(StandardCharsets.UTF_8));
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format("%02x", b));
            }
            return sb.toString();
        } catch (Exception e) {
            throw new IllegalStateException("计算内容 sha256 失败：" + e.getMessage(), e);
        }
    }

    /**
     * 内容看起来像二进制吗。
     *
     * <p>判据：包含 NUL 字符，或控制字符（除 \t \n \r）占比超过 1%。两条都是源码文本不可能满足的；
     * 反过来，任何合法的 UTF-8 源码都不会被误判。</p>
     *
     * @param content 内容（可空）
     * @return true = 像二进制
     */
    static boolean looksBinary(String content) {
        if (content == null || content.isEmpty()) {
            return false;
        }
        int control = 0;
        for (int i = 0; i < content.length(); i++) {
            char c = content.charAt(i);
            if (c == '\u0000') {
                return true;
            }
            if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') {
                control++;
            }
        }
        return control * 100 > content.length();
    }
}
