package com.bank.aird.service.codegen;

import com.bank.aird.common.BusinessException;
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
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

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
 * <p><b>P0-2 起这里有两个写入入口，语义相反，不要混用</b>：</p>
 * <ul>
 *   <li>{@link #saveForTask}：<b>整任务替换</b>（先删后插）。用于"重新生成了一整版"。</li>
 *   <li>{@link #applyRetriedFiles}：<b>按路径就地合并</b>（只 UPDATE 命中行，不删不插）。
 *       用于"用户只勾了几个文件重做"。未勾选行逐字节不动是它的<b>目的</b>，不是副作用。</li>
 * </ul>
 * <p>"删不删"是语义差异而不是开关差异，所以它们是两个方法而不是一个 boolean 参数
 * （理由见 {@link #applyRetriedFiles} 的说明）。</p>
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

    // ---------- P0-2 按文件重做：按路径就地合并 ----------

    /**
     * 把「按文件重做」的产出<b>就地合并</b>回该任务的产物。
     *
     * <h3>为什么不给 {@link #saveForTask} 加一个 {@code merge} 布尔开关</h3>
     * <p>"删不删"是<b>语义差异</b>不是开关差异。{@code saveForTask} 里
     * {@code deleteByTaskId} + {@code flush} 那一整段注释专门解释"为什么必须这样"（Hibernate 动作
     * 排序会让 insert 先于 delete 而撞唯一键）。加个 boolean 等于让两条<b>相反</b>的语义共用一段
     * "为什么"，半年后没人说得清 {@code true} 是什么意思 —— 而猜错的代价是一整版产物消失。</p>
     *
     * <h3>为什么不"读旧 → 删全部 → 重插全部"</h3>
     * <ol>
     *   <li>语义错：这不是"重新生成了一版"，是"改了几个文件"；</li>
     *   <li>把未变行的 {@code id}/{@code created_at} 全改掉，产物表从此没有"这个文件是哪一次
     *       生成的"——{@code created_at} 是 PRD H1 里"未勾选行逐字节不动"要核对的列之一；</li>
     *   <li>并发下 {@code delete + insert} 正是唯一键 {@code (task_id, file_path)} 会炸的形态。</li>
     * </ol>
     * <p><b>不删 → 不需要 flush → 唯一键风险从结构上消失</b>（不只是"没触发"）。</p>
     *
     * <h3>三条硬约束（违反即缺陷）</h3>
     * <ol>
     *   <li><b>未选中的行一个字节都不碰</b>：不进写路径，也不"写回原值"（写回会改
     *       {@code created_at}，等于留下"动过"的痕迹）；</li>
     *   <li><b>路径集合不增不减</b>：只更新命中行；模型返回的未勾选路径<b>一律不插入</b>，
     *       进 {@code extraDiscarded}；选中路径在库里没有行 → <b>整体拒绝</b>（不新增、不静默跳过）；</li>
     *   <li><b>sha256 一律重算</b>，不信任模型给的任何 hash —— 它与提交链路、对账链路是同一口径，
     *       两处口径分叉会出现"对账判 mismatched 而重做说没越界"。</li>
     * </ol>
     *
     * <h3>事务：{@code REQUIRES_NEW}，与 {@link #saveForTask} 同一条语义</h3>
     * <p>与 {@code saveForTask} 的理由不完全相同，这里更强：合并要么全成、要么全不动。
     * 用 {@code REQUIRED} 时，外层只要因任何原因回滚（例如调用方随后的审计写失败），
     * 一次已经"报告成功"的重做就会静默消失，而用户手上已经有"已更新 K 个文件"的页面。</p>
     *
     * @param taskId        任务
     * @param selectedPaths 用户勾选的路径（必须都在库里存在）
     * @param retriedFiles  模型返回的产物（可能是勾选集之外的东西，要被丢弃）
     * @return 合并报告（updated / unchanged / extraDiscarded / missing 四类分开）
     * @throws com.bank.aird.common.BusinessException 409：选中路径在库里不存在 / 选中了二进制行 /
     *                                               重做把内容改成了二进制
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public MergeReport applyRetriedFiles(Long taskId, List<String> selectedPaths,
                                         List<PlatformGenCoordinator.GenArtifact> retriedFiles) {
        if (taskId == null) {
            throw new IllegalArgumentException("taskId 不能为空");
        }
        List<String> selected = normalizePaths(selectedPaths);
        if (selected.isEmpty()) {
            throw BusinessException.badRequest("未选中任何文件，无法按文件重做");
        }
        Map<String, CodeGenFile> rowsByPath = new LinkedHashMap<>();
        for (CodeGenFile row : repository.findByTaskIdOrderByFilePathAsc(taskId)) {
            rowsByPath.put(row.getFilePath(), row);
        }

        // ① 选中路径必须都在库里：缺一个就整体拒绝。
        //    不许"跳过它继续写其余的"——那会得到一个"部分更新"的产物，而页面会报成功；
        //    也不许"当成新增插进去"——那条路径的上一版内容本来就不存在，"在旧版上改"无从谈起。
        List<String> absent = selected.stream().filter(path -> !rowsByPath.containsKey(path)).toList();
        if (!absent.isEmpty()) {
            throw BusinessException.conflict("这些文件在该任务的产物里没有记录，没有可对照的上一版，"
                    + "无法按文件重做：" + String.join("、", absent));
        }
        // ② 二进制行不能作为重做目标：平台不保存它的内容，"在旧版上改"物理上做不到。
        //    点名拒绝，不静默跳过（跳过会让用户以为改完了）。
        List<String> binaryPaths = selected.stream()
                .filter(path -> BINARY_UNSUPPORTED.equals(rowsByPath.get(path).getChangeHint()))
                .toList();
        if (!binaryPaths.isEmpty()) {
            throw BusinessException.conflict("这些文件平台不保存内容（二进制），无法按文件重做，"
                    + "请改用整任务重新生成：" + String.join("、", binaryPaths));
        }

        // ③ 分拣模型返回：勾选的进候选，未勾选的一律丢弃并记账（绝不落库）
        Map<String, PlatformGenCoordinator.GenArtifact> incoming = new LinkedHashMap<>();
        List<String> extraDiscarded = new ArrayList<>();
        if (retriedFiles != null) {
            for (PlatformGenCoordinator.GenArtifact artifact : retriedFiles) {
                String path = artifact == null ? null : trimToNull(artifact.filePath());
                if (path == null) {
                    // 路径为空的行在生成阶段就被判过一次；走到这里说明上游改了契约，
                    // 与 saveForTask 同口径：宁可少一行也不写空路径
                    log.warn("按文件重做收到空路径产物，已忽略：taskId={} className={}",
                            taskId, artifact == null ? null : artifact.className());
                    continue;
                }
                if (!selected.contains(path)) {
                    extraDiscarded.add(path);
                    continue;
                }
                incoming.putIfAbsent(path, artifact);   // 同一路径返回多次：以第一条为准（顺序稳定）
            }
        }

        List<String> updatedPaths = new ArrayList<>();
        List<String> unchangedPaths = new ArrayList<>();
        List<String> missingPaths = new ArrayList<>();
        List<CodeGenFile> changed = new ArrayList<>();
        for (String path : selected) {
            CodeGenFile row = rowsByPath.get(path);
            PlatformGenCoordinator.GenArtifact artifact = incoming.get(path);
            if (artifact == null) {
                // 勾了但模型没返回：不是 0，也不是"成功"。行保持原样，交给调用方报 PARTIAL。
                missingPaths.add(path);
                continue;
            }
            String content = artifact.content();
            if (looksBinary(content)) {
                // 与 saveForTask 的口径差异是刻意的：那里"照实落一行 BINARY_UNSUPPORTED"，
                // 因为那是"这一版产物"的诚实记录；这里若照做，会把一个原本可用的文本行
                // 换成"平台不保存内容"，用户下一次连重做都做不了。
                throw BusinessException.conflict("模型返回的内容疑似二进制，拒绝写入（会把可用产物变成"
                        + "不可导出的行）：" + path);
            }
            if (java.util.Objects.equals(row.getContent(), content)) {
                // 逐字节相同 → 不写库。省一次写，也让"点了没反应"在响应里有名字（内容未变）。
                // 不写库同时也是 H1 的证据：这条路径的 created_at 一分不差。
                unchangedPaths.add(path);
                continue;
            }
            row.setContent(content);
            // sha256 一律重算：不信任模型给的 hash。少了这一句，对账会判 mismatched。
            row.setSha256(content == null ? null : sha256(content));
            // change_hint 沿用 actionOf(模型声明)，与 saveForTask 同口径；不做索引推断。
            row.setChangeHint(CommitFileActions.actionOf(artifact.changeType()));
            // createdAt 保持不动 —— 它是"这个文件是哪一次生成的"，改掉就等于重插一行
            changed.add(row);
            updatedPaths.add(path);
        }
        if (!changed.isEmpty()) {
            repository.saveAll(changed);
            // flush 不是为了性能，是为了让"写失败"在这里就抛出来：REQUIRES_NEW 回滚后
            // 产物仍是重做前那一整版；若等到提交时才炸，调用方已经拿到过"合并成功"的中间结论。
            repository.flush();
        }
        log.info("按文件重做合并完成：taskId={} 选中={} 更新={} 未变={} 未返回={} 越界丢弃={}",
                taskId, selected.size(), updatedPaths.size(), unchangedPaths.size(),
                missingPaths.size(), extraDiscarded.size());
        return new MergeReport(updatedPaths, unchangedPaths, extraDiscarded, missingPaths);
    }

    /**
     * 按文件重做的合并结果。
     *
     * <p><b>四类必须分开计数</b>（PRD H2）：它们对应三种完全不同的下一步动作——
     * {@code updated} 不用管；{@code unchanged} 也不用管（模型给了但没改）；
     * {@code missing} 要"再点一次"；{@code extraDiscarded} 要"把那几个也勾上"。
     * 合并成一个 0 或一句"部分失败"，用户就无法决定下一步。</p>
     *
     * @param updatedPaths        实际更新了内容 + sha256 + change_hint 的路径
     * @param unchangedPaths      模型返回了、但内容与旧行逐字节相同（未写库）的路径
     * @param extraDiscardedPaths 模型返回了、但用户没勾（未写库，保持上一版）的路径
     * @param missingPaths        用户勾了、但模型没返回的路径（行保持原样）
     */
    public record MergeReport(List<String> updatedPaths, List<String> unchangedPaths,
                              List<String> extraDiscardedPaths, List<String> missingPaths) {

        public MergeReport {
            updatedPaths = updatedPaths == null ? List.of() : List.copyOf(updatedPaths);
            unchangedPaths = unchangedPaths == null ? List.of() : List.copyOf(unchangedPaths);
            extraDiscardedPaths = extraDiscardedPaths == null ? List.of() : List.copyOf(extraDiscardedPaths);
            missingPaths = missingPaths == null ? List.of() : List.copyOf(missingPaths);
        }

        /** 实际更新的行数（PRD 的 K）。 */
        public int updated() {
            return updatedPaths.size();
        }

        /** 内容未变的行数。 */
        public int unchanged() {
            return unchangedPaths.size();
        }

        /** 越界丢弃的路径数（PRD 的 D）。 */
        public int extraDiscarded() {
            return extraDiscardedPaths.size();
        }

        /** 未返回的路径数（PRD 的 U）。 */
        public int missing() {
            return missingPaths.size();
        }

        /** 勾选总数（PRD 的 N）= 更新 + 未变 + 未返回。 */
        public int selected() {
            return updatedPaths.size() + unchangedPaths.size() + missingPaths.size();
        }

        /** 勾选路径里模型真的返回了几条（PRD 的 M）。 */
        public int returned() {
            return updatedPaths.size() + unchangedPaths.size();
        }

        /** 是否全部勾选路径都返回了（false → 调用方必须报 PARTIAL，不得报"成功"）。 */
        public boolean allReturned() {
            return missingPaths.isEmpty();
        }

        /** 是否有任何越界被丢弃（调用方要留痕 + 页面可展开）。 */
        public boolean hasDiscarded() {
            return !extraDiscardedPaths.isEmpty();
        }
    }

    // ---------- 内部 ----------

    /** 路径归一：去首尾空格、丢空白、去重（保持原顺序）。 */
    private static List<String> normalizePaths(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> ordered = new LinkedHashSet<>();
        for (String path : paths) {
            String normalized = trimToNull(path);
            if (normalized != null) {
                ordered.add(normalized);
            }
        }
        return List.copyOf(ordered);
    }

    private static String trimToNull(String s) {
        if (s == null) {
            return null;
        }
        String trimmed = s.trim();
        return trimmed.isEmpty() ? null : trimmed;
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
