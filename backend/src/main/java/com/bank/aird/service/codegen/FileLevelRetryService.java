package com.bank.aird.service.codegen;

import com.bank.aird.ai.AiCallContext;
import com.bank.aird.ai.AiGateway;
import com.bank.aird.ai.AiResult;
import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.codegen.CodeGenFileVO;
import com.bank.aird.dto.codegen.FileRetryRequest;
import com.bank.aird.dto.codegen.FileRetryVO;
import com.bank.aird.entity.CodeGenFile;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.Requirement;
import com.bank.aird.entity.UserStory;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.MergedStageEnum;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.repository.UserStoryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 按文件粒度的重做（P0-2）：<b>用户在某个代码生成任务的产物里勾几个文件，只让模型重写这几个，
 * 再按路径就地合并回同一批 {@code code_gen_file}。</b>
 *
 * <h3>为什么落点在「任务 + code_gen_file」，而不是打回链路或 artifact_result</h3>
 * <ol>
 *   <li>⑤ 代码生成<b>没有打回卡点</b>（{@code StageRejectService.GATE_STATUS} 里没有它）；</li>
 *   <li>打回链路<b>不经过</b> {@link PlatformGenCoordinator}，它写的是 {@code artifact_result}；</li>
 *   <li><b>全仓唯一存着"上一版内容"的地方就是 {@code code_gen_file}</b>——
 *       {@code artifact_result} 没有 {@code content}/{@code sha256} 列，
 *       {@code ArtifactResultService} 写入时把正文丢掉。在打回链上做"带上一版内容的重跑"
 *       物理上做不到；挂在打回上，{@code /patch-bundle} 导出的还是旧内容。</li>
 * </ol>
 *
 * <h3>取数口径：只按 {@code (task_id, file_path)} 精确取，取不到就拒绝</h3>
 * <p>不按文件名模糊匹配、不跨任务兜底、不读 {@code skill_execution_log.structured_output_json}
 * （审计日志会被清理/脱敏/采样，且里面是 {@code fileName} 不是路径，对上还得靠猜——
 * 把日志升格成业务输入是错的）。<b>取不到该路径的行 → 409 并点名全部缺失路径，
 * {@code AiClient} 零调用；绝不静默降级成"整任务重新生成"</b>——那会让用户以为改了一个文件，
 * 实际付了整版的钱、拿回一整套新产物。</p>
 *
 * <h3>三条不变式（违反即缺陷）</h3>
 * <ol>
 *   <li><b>不碰 {@code artifact_result}</b>：那是自动闭环（④→⑧）的门禁依据，本操作一行都不写；</li>
 *   <li><b>不新增第二个写入口</b>：产物只经 {@link GeneratedFileStore#applyRetriedFiles} 就地合并，
 *       与 {@code saveForTask}（整任务替换）共用同一张表但<b>语义相反</b>；</li>
 *   <li><b>失败不改任务状态</b>：见 {@link #recordFailure}。</li>
 * </ol>
 *
 * <h3>顺序铁律：先调模型，后合并写库</h3>
 * <p>合并是最后一步、单事务（{@code REQUIRES_NEW}），任何失败点都不会留下"改了一半的产物"。
 * 反过来写（先写库再调模型）一次模型抖动就会让产物变成半套。</p>
 */
@Service
public class FileLevelRetryService {

    private static final Logger log = LoggerFactory.getLogger(FileLevelRetryService.class);

    /**
     * 允许按文件重做的任务状态白名单。
     *
     * <p><b>为什么必须拒绝 {@code PUSHED / MR_CREATED / REVIEWING / VERIFIED}</b>：已推送的任务分支上
     * 就是"这一版产物"，只改库不重推 → 库里与分支两份真相 → 下一次 {@code verify-commit} 会按 manifest
     * 逐文件比 sha256 判 {@code mismatched} 并标 {@code BLOCKED_VERIFY_FAILED}——
     * <b>用户做了正确的事，却拿到"你改坏了平台产物"</b>。"顺便重推"也不成立：重新提交本身非幂等
     * （{@code PlatformGenCoordinator} 为此专门分出 {@code COMMIT_UNCONFIRMED} 子态）。</p>
     *
     * <p>{@code COMMIT_UNCONFIRMED / CLAIMED / CLAIM_EXCEPTION} 同理挡在门外：它们都意味着
     * 代码可能已经在分支上了。</p>
     */
    private static final Set<CodeGenStatus> RETRYABLE_STATUSES = EnumSet.of(
            CodeGenStatus.GENERATED, CodeGenStatus.FAILED,
            CodeGenStatus.BLOCKED, CodeGenStatus.TERMINATED);

    /**
     * 「还没生成过产物」的状态。
     *
     * <p>单独分出来<b>只是为了文案</b>（判定一律走白名单）：对这类任务说"新建任务重生成"是废话
     * ——它本来就没有产物，用户需要的是"等它跑完"。</p>
     *
     * <p><b>【P0-1】为什么把 {@code PLAN_PENDING} / {@code PLAN_CONFIRMED} 也放进来</b>：
     * 计划态同样是"零产物"。若不放，用户点『按文件重做』会收到 {@link #PUSHED_GUIDANCE} 那段
     * 「已推送/已建 MR…两条出路是新建任务重新生成」——而任务连生成都还没开始，
     * 那两句出路全是错的话术，用户会被指着走错路。
     * 判据：{@code ChangePlanStatusCopyTest#j20} 断言响应里<b>不出现</b>"已推送"。</p>
     */
    private static final Set<CodeGenStatus> PRE_GENERATION_STATUSES = EnumSet.of(
            CodeGenStatus.PENDING, CodeGenStatus.MODE_SELECTED, CodeGenStatus.GENERATING,
            CodeGenStatus.PLAN_PENDING, CodeGenStatus.PLAN_CONFIRMED);

    /**
     * 状态被白名单挡下时给出的<b>两条出口</b>。
     *
     * <p>只说"不允许"等于把人堵在门口：用户推完才发现要改，会以为这是个 bug。正确出路是
     * <b>新建一个代码生成任务重新生成，再走一次提交流程</b>——不是"没有出路"，只是不走这个按钮。</p>
     */
    private static final String PUSHED_GUIDANCE =
            "该任务的产物已推进到仓库（已推送/已建 MR/评审中/已核实），平台不允许只改库不重推——"
                    + "否则库里与分支会是两份真相，下一次核对提交会把你自己改动的结果判成『产物损坏』。"
                    + "两条出路：① 新建一个代码生成任务重新生成这几个文件，再走一次提交流程；"
                    + "② 直接在特性分支上改完自行提交，并重新触发一次核对提交。";

    /** {@code file_retry_extra_files} 的列宽（VARCHAR(2000)，见 V46）。 */
    private static final int EXTRA_FILES_MAX_CHARS = 2000;

    /** {@code error_message} 的列宽（VARCHAR(2000)）。 */
    private static final int ERROR_MESSAGE_MAX_CHARS = 2000;

    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RequirementRepository requirementRepository;
    private final UserStoryRepository userStoryRepository;
    private final GeneratedFileStore generatedFileStore;
    private final CodeGenConcurrencyService concurrencyService;
    private final AiGateway aiGateway;
    private final com.bank.aird.service.AuditLogService auditLogService;

    /**
     * 旧内容合计的上限（字符）。超过就 409 拒绝、<b>不截断</b>：
     * 拿半个文件让模型改，产出的是"看起来成功、实则更坏"的一版。
     *
     * <p>与 {@code AiPromptVars} 同一个配置键——两处各读一次是为了不改它的既有签名；
     * 值必须一致，否则这里放过、那里截断。</p>
     */
    @Value("${app.ai.max-input-chars:60000}")
    private int maxInputChars = 60000;

    /**
     * 「按文件重做」的次数上限（{@code 0} = 关闭本功能）。
     *
     * <p><b>为什么不复用 {@code app.codegen.retry-default}</b>：那个数是"整任务生成重试了几轮"
     * （{@code code_gen_task.retry_round}），与本需求是两笔账。共用一个数会让"改一个数同时动两件事"。
     * 文件级重做不走打回，因此也<b>不受</b> {@code StageRejectService.maxRounds} 约束——
     * 必须有自己的上限，否则"连续 3 次后转人工"那道防线会在新端点上被绕过。</p>
     */
    @Value("${app.codegen.file-retry.max-rounds:3}")
    private int maxRounds = 3;

    public FileLevelRetryService(CodeGenTaskRepository codeGenTaskRepository,
                                 RequirementRepository requirementRepository,
                                 UserStoryRepository userStoryRepository,
                                 GeneratedFileStore generatedFileStore,
                                 CodeGenConcurrencyService concurrencyService,
                                 AiGateway aiGateway,
                                 com.bank.aird.service.AuditLogService auditLogService) {
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.requirementRepository = requirementRepository;
        this.userStoryRepository = userStoryRepository;
        this.generatedFileStore = generatedFileStore;
        this.concurrencyService = concurrencyService;
        this.aiGateway = aiGateway;
        this.auditLogService = auditLogService;
    }

    // ==================== 只读列表（J20 / J21） ====================

    /**
     * 某任务的已落库产物清单（<b>纯读</b>）。
     *
     * <p><b>只读是硬约束</b>：不改状态、不写审计、不动 {@code updated_at}——与既有
     * {@code GET /code-gen/tasks/{id}/artifacts-rejected} 同一条口径。一个"看一眼列表"
     * 就改了任务行的端点，会让"谁在什么时候动过这个任务"永远说不清。</p>
     *
     * <p><b>返回码写死三档</b>（不许写成"空列表或 404"那种两种都算的断言）：</p>
     * <ul>
     *   <li>任务不存在 → <b>404</b>（语义就是"没有这个任务"）；</li>
     *   <li>任务存在、零产物 → <b>200 + 空数组</b>（资源存在、集合为空——这是<b>默认形态</b>：
     *       纯自动闭环（④→⑧）只写 {@code artifact_result}，一个字都不进 {@code code_gen_file}）；</li>
     *   <li>有产物 → 200 + 列表。</li>
     * </ul>
     * <p>把"任务在、但没产物"也返 404 是错的：404 的语义是"任务不存在"（bug），
     * 而"这个需求没跑过平台生成"是正常态，两者的引导完全不同。</p>
     *
     * @param taskId 任务
     * @return 按路径排序的清单项（不含正文，见 {@link CodeGenFileVO}）
     * @throws BusinessException 404：任务不存在
     */
    public List<CodeGenFileVO> listFiles(Long taskId) {
        requireTask(taskId);
        return generatedFileStore.listByTask(taskId).stream()
                .map(CodeGenFileVO::of)
                .toList();
    }

    /**
     * 该任务有多少条已落库产物。
     *
     * <p><b>这是"能不能按文件重做"与"能不能导出补丁包"的唯一派生点</b>：两个入口
     * （{@code POST .../retry-files} 与任务 VO 上的 {@code patchBundleAvailable}）都必须从这里取，
     * 不许一处查产物计数、另一处查任务 {@code status}——那是<b>最容易分叉的一对</b>
     * （今天恰好一致，明天一定不一致：{@code FAILED} 既可能是"生成失败、没有产物"，
     * 也可能是"平台代你 push 失败、产物完好"）。</p>
     *
     * @param taskId 任务
     * @return 行数；{@code null} → 0
     */
    public long countFiles(Long taskId) {
        return generatedFileStore.countByTask(taskId);
    }

    /**
     * 该任务有没有可用的落库产物（= 两个入口是否可用）。
     *
     * @param taskId 任务
     * @return true = 有产物，可导出补丁包、可按文件重做
     */
    public boolean filesAvailable(Long taskId) {
        return countFiles(taskId) > 0;
    }

    // ==================== 按文件重做 ====================

    /**
     * 重做用户勾选的若干文件，并按路径就地合并回该任务的产物。
     *
     * <p><b>本方法刻意不带 {@code @Transactional}</b>：方法体里有一次模型调用（真实模式内部还是两次：
     * 生成 + 评审）。把一次网络往返关进数据库事务，会在整段网络时间里持有连接，且任何失败都会把
     * 已经算好的一切一起回滚。事务边界落在 {@link GeneratedFileStore#applyRetriedFiles} 里——
     * 那里才是"要么全成、要么全不动"的地方。</p>
     *
     * @param taskId       任务
     * @param operatorId   操作人 id（审计）
     * @param operatorName 操作人姓名（审计）
     * @param request      勾选路径 + 可选的乐观校验 + 可选原因
     * @return 三态结果与四个数（见 {@link FileRetryVO}）
     * @throws BusinessException 404 任务/需求不存在；409 状态不在白名单、无产物、额度用尽、
     *                           勾选路径取不到上一版、体量超限、内容变二进制、并发冲突；400 未选文件
     */
    public FileRetryVO retryFiles(Long taskId, Long operatorId, String operatorName, FileRetryRequest request) {
        CodeGenTask task = requireTask(taskId);
        // ① 状态白名单：先于任何读写产物（J11）。已推进到仓库的任务一律拒绝并给两条出口。
        requireRetryableStatus(task);
        // ② 额度：只在成功时 +1，达上限 → 409，出路是「整任务重新生成」而不是"稍后再试"
        requireQuota(task);

        Requirement requirement = requirementRepository.findById(task.getRequirementId())
                .orElseThrow(() -> BusinessException.notFound(
                        "代码生成任务关联的需求不存在: " + task.getRequirementId()));
        List<String> selected = normalizePaths(request == null ? null : request.paths());
        if (selected.isEmpty()) {
            throw BusinessException.badRequest("未选中任何文件，无法按文件重做");
        }

        // ③ 按 (task_id, file_path) 精确取上一版：一处取不到就整体拒绝，绝不降级成整任务重跑（J19）
        Map<String, CodeGenFile> rowsByPath = loadRows(taskId);
        if (rowsByPath.isEmpty()) {
            throw BusinessException.conflict("该任务没有已落库的产物，没有可对照的上一版，无法按文件重做。"
                    + "请先发起一次代码生成（POST /api/v1/code-gen/tasks）。");
        }
        requireAllSelectedPresent(selected, rowsByPath);
        requireTextTargets(selected, rowsByPath);
        requireExpectedSha256(request == null ? null : request.expectedSha256(), rowsByPath);
        requireInputWithinLimit(selected, rowsByPath);

        // ④ 与整任务生成同一把锁：同需求并发 → 第二个 409；不会"各拿一份旧版、后写覆盖先写"
        int attemptRound = currentRetryRound(task) + 1;
        String reqCode = requirement.getCode();
        String planCode = requirement.getPlanId() == null ? "PLAN" : String.valueOf(requirement.getPlanId());
        CodeGenConcurrencyService.LockHandle handle = concurrencyService.acquire(planCode, reqCode);
        try {
            AiCallContext.FileRetryScope scope = new AiCallContext.FileRetryScope(
                    retryFilesOf(selected, rowsByPath), List.copyOf(rowsByPath.keySet()));
            AiCallContext ctx = new AiCallContext(SkillStageEnum.CODE_GENERATE,
                    MergedStageEnum.CODE_GEN_REVIEW, requirement.getId(), null, attemptRound, taskId, scope);

            List<Map<String, Object>> modelFiles;
            boolean modelGaveNothing;
            try {
                AiResult<List<Map<String, Object>>> result = aiGateway.fileResults(
                        ctx, requirement, promptStoryOf(requirement), MergedStageEnum.CODE_GEN_REVIEW,
                        attemptRound, false);
                modelFiles = result == null ? null : result.value();
                // 「什么都没给」与「少给了几条」是两件事：前者是 FAILED，后者是 PARTIAL（J07）。
                // 拼成一个"空列表就都算失败"会把 J07 那种"唯一勾的文件没回来"也报成失败，
                // 而那条用例的正确结论是"部分完成、已更新的不回滚"。
                modelGaveNothing = modelFiles == null;
            } catch (RuntimeException e) {
                // 【J08】失败时任务状态与调用前逐字相同，只写 errorMessage；绝不调 markTaskFailed。
                // 理由：FAILED 在本仓表示"这次生成没有可用产物"，而重做失败时旧产物完整可用——
                // 标 FAILED 会让路径C 的用户以为素材没了，不敢导出、去重新生成，白花钱。
                recordFailure(task, e);
                auditFailure(requirement.getId(), operatorId, operatorName, taskId, selected, e);
                throw e;
            }

            // ⑤ 分拣：勾选的（内容非空）→ 采纳候选；未勾选但内容真的变了 → 交给合并层丢弃并记账；
            //    未勾选但内容与旧行逐字节相同 → 直接不往下传（重复回显不是越界，见 sift）
            List<PlatformGenCoordinator.GenArtifact> incoming = sift(modelFiles, selected, rowsByPath);

            // ⑥ 就地合并（单事务、REQUIRES_NEW）：路径集合不增不减，未勾选行一个字节不动
            GeneratedFileStore.MergeReport report =
                    generatedFileStore.applyRetriedFiles(taskId, selected, incoming);

            int updated = report.updated();
            String result = FileRetryVO.resultOf(updated, report.missingPaths(), modelGaveNothing);
            int newRound = currentRetryRound(task);
            if (updated > 0) {
                // 【J13】额度只在"至少一条路径被采纳并写入"时 +1：
                // missing / 全越界 / 模型异常都不加。额度是给"人决定再试一次"的预算，
                // 不是对"模型抽风"的罚款——按失败计数，用户会被自己无法控制的原因扣光额度。
                newRound = attemptRound;
                task.setFileRetryRound(newRound);
                task.setFileRetryAt(Instant.now());
                // 越界清单落一列（不是 errorMessage！那一列是"任务失败原因"，写进去会让一个
                // 成功的任务在列表里显示成失败）。一条都没有时写空串而不是 NULL：
                // "记录了、一条都没有"与"没记录"必须可区分。
                task.setFileRetryExtraFiles(extraFilesColumn(report.extraDiscardedPaths()));
                task.setUpdatedAt(Instant.now());
                codeGenTaskRepository.save(task);
            }
            auditSuccess(requirement.getId(), operatorId, operatorName, task, selected, report,
                    result, newRound, request == null ? null : request.reason());
            log.info("按文件重做完成：taskId={} result={} 选中={} 更新={} 未变={} 未返回={} 越界={} round={}",
                    taskId, result, selected.size(), updated, report.unchanged(),
                    report.missing(), report.extraDiscarded(), newRound);
            return new FileRetryVO(result, newRound, updated, report.unchanged(),
                    report.extraDiscardedPaths(), report.missingPaths());
        } finally {
            concurrencyService.release(handle);
        }
    }

    // ==================== 校验 ====================

    private CodeGenTask requireTask(Long taskId) {
        if (taskId == null) {
            throw BusinessException.notFound("代码生成任务不存在: null");
        }
        return codeGenTaskRepository.findById(taskId)
                .orElseThrow(() -> BusinessException.notFound("代码生成任务不存在: " + taskId));
    }

    private void requireRetryableStatus(CodeGenTask task) {
        CodeGenStatus status = task.getStatus();
        if (status != null && RETRYABLE_STATUSES.contains(status)) {
            return;
        }
        String current = status == null ? "UNKNOWN" : status.name() + "（" + status.getLabel() + "）";
        // 文案必须按"为什么不能"分岔：还没生成的任务与已推进仓库的任务，用户的下一步动作完全不同。
        // 对"还没生成"说"你去新建任务重生成"是废话（它本来就没有产物），对"已推送"说"等它跑完"是误导。
        if (status != null && PRE_GENERATION_STATUSES.contains(status)) {
            // 【P0-1】计划态要单独说，不能共用"等它跑完"：这时平台<b>在等人点确认</b>，
            // 不是在自己跑。对用户说"等代码生成跑完"，他会一直等一个不会来的结果。
            if (status == CodeGenStatus.PLAN_PENDING || status == CodeGenStatus.PLAN_CONFIRMED) {
                throw BusinessException.conflict("当前任务状态为 " + current
                        + "，还没有可重做的产物。本次是「改动计划」阶段：请先在页面上确认改动计划"
                        + "（确认并开始生成）并等产物落库，之后即可按文件重做。");
            }
            throw BusinessException.conflict("当前任务状态为 " + current
                    + "，还没有可重做的产物。请先让本次代码生成跑完（产物落库后即可按文件重做）；"
                    + "若要重新发起整任务生成，用 POST /api/v1/code-gen/tasks。");
        }
        throw BusinessException.conflict("当前任务状态为 " + current + "，不能按文件重做。" + PUSHED_GUIDANCE);
    }

    private void requireQuota(CodeGenTask task) {
        if (maxRounds <= 0) {
            throw BusinessException.conflict("按文件重做功能已关闭（app.codegen.file-retry.max-rounds=0）。"
                    + "需要改动产物请走「整任务重新生成」。");
        }
        if (currentRetryRound(task) >= maxRounds) {
            // 文案必须指向正确出路。写成「稍后再试」是把"没额度了"说成"网络慢"，
            // 用户会一直点，而每一轮都必然 409。
            throw BusinessException.conflict("该任务已用完按文件重做的次数（上限 " + maxRounds
                    + " 次，已用 " + currentRetryRound(task) + " 次）。正确出路是【整任务重新生成】"
                    + "（POST /api/v1/code-gen/tasks），不是再点一次本按钮。");
        }
    }

    private Map<String, CodeGenFile> loadRows(Long taskId) {
        Map<String, CodeGenFile> rowsByPath = new LinkedHashMap<>();
        for (CodeGenFile row : generatedFileStore.listByTask(taskId)) {
            if (row == null || row.getFilePath() == null) {
                continue;
            }
            rowsByPath.put(row.getFilePath(), row);
        }
        return rowsByPath;
    }

    /**
     * 勾选路径必须都在库里有行——<b>缺一条就整体拒绝并点名全部缺失路径</b>。
     *
     * <p>不许"跳过它继续写其余的"（那会得到半套产物，而页面报成功）；
     * 也不许"当成新增插进去"（那条路径的上一版内容本来就不存在，"在旧版上改"无从谈起）；
     * 更不许"找不到就整任务重跑一遍"（用户以为改了一个文件，实际付了整版的钱、拿回一整套新产物）。</p>
     */
    private void requireAllSelectedPresent(List<String> selected, Map<String, CodeGenFile> rowsByPath) {
        List<String> absent = new ArrayList<>();
        for (String path : selected) {
            if (!rowsByPath.containsKey(path)) {
                absent.add(path);
            }
        }
        if (!absent.isEmpty()) {
            throw BusinessException.conflict("这些文件在该任务的产物里没有记录，取不到上一版内容，"
                    + "无法按文件重做（本次一次模型都没调，产物一个字节未动）：" + String.join("、", absent)
                    + "。请刷新产物列表后重新勾选；若该文件已被删除或改名，请走「整任务重新生成」。");
        }
    }

    /**
     * 被勾选的行必须能提供"上一版内容"。
     *
     * <p>两种行不行，理由不同但结论一样——<b>点名拒绝，不静默跳过</b>（跳过会让用户以为改完了）：</p>
     * <ul>
     *   <li>{@code BINARY_UNSUPPORTED}：平台<b>没有保存</b>它的内容，"在旧版上改"物理上做不到；
     *       而且它进了产物集，导出侧本来就整包拒绝。</li>
     *   <li>内容为 {@code null}/{@code 空白}的删除项：没有正文可喂给模型。</li>
     * </ul>
     */
    private void requireTextTargets(List<String> selected, Map<String, CodeGenFile> rowsByPath) {
        List<String> binaries = new ArrayList<>();
        List<String> empty = new ArrayList<>();
        for (String path : selected) {
            CodeGenFile row = rowsByPath.get(path);
            if (GeneratedFileStore.BINARY_UNSUPPORTED.equals(row.getChangeHint())) {
                binaries.add(path);
            } else if (row.getContent() == null || row.getContent().isBlank()) {
                empty.add(path);
            }
        }
        if (!binaries.isEmpty()) {
            throw BusinessException.conflict("这些文件平台不保存内容（二进制），无法按文件重做，"
                    + "请改用整任务重新生成：" + String.join("、", binaries));
        }
        if (!empty.isEmpty()) {
            throw BusinessException.conflict("这些文件在库里没有正文（删除项或历史空行），"
                    + "没有可对照的上一版，无法按文件重做：" + String.join("、", empty));
        }
    }

    /**
     * 可选的乐观校验（{@code expectedSha256}）：库里当前 sha256 与前端看到的不一致 → 409。
     *
     * <p>本功能<b>不幂等</b>（同一请求重发会基于上一次产出再改一次，模型非确定性），
     * 所以"页面上的那一版"和"库里这一版"必须能对上。前端勾选时带着列表给的 sha256，
     * 中途有人整任务重生成过 → 立刻 409 而不是"照着过期内容改一遍"。</p>
     */
    private void requireExpectedSha256(Map<String, String> expected, Map<String, CodeGenFile> rowsByPath) {
        if (expected == null || expected.isEmpty()) {
            return;
        }
        List<String> mismatched = new ArrayList<>();
        for (Map.Entry<String, String> entry : expected.entrySet()) {
            String path = trimToNull(entry.getKey());
            String want = entry.getValue() == null ? null : entry.getValue().trim();
            if (path == null || want == null || want.isEmpty()) {
                continue;   // 没给期望值 = 不校验这一条，不是"期望为空"
            }
            CodeGenFile row = rowsByPath.get(path);
            if (row == null || !want.equals(row.getSha256())) {
                mismatched.add(path);
            }
        }
        if (!mismatched.isEmpty()) {
            throw BusinessException.conflict("产物已被改变（这些文件的 sha256 与提交时不一致），"
                    + "请刷新后重试：" + String.join("、", mismatched));
        }
    }

    /**
     * 体量护栏：勾选文件的旧内容合计超过 {@code app.ai.max-input-chars} → 409，<b>不截断</b>。
     *
     * <p>截断的后果不是"少一点上下文"，而是<b>模型拿到半个文件去改</b>，产出"看起来成功、
     * 实则更坏"的一版——那种坏没有报错，只有人读代码时才看得出来。</p>
     */
    private void requireInputWithinLimit(List<String> selected, Map<String, CodeGenFile> rowsByPath) {
        long total = 0;
        for (String path : selected) {
            String content = rowsByPath.get(path).getContent();
            total += content == null ? 0 : content.length();
        }
        if (total > maxInputChars) {
            throw BusinessException.conflict("勾选的 " + selected.size() + " 个文件旧内容合计 " + total
                    + " 字符，超过单次输入上限 " + maxInputChars
                    + "（app.ai.max-input-chars）。本次一次模型都没调、产物未改动。"
                    + "请减少勾选数量分批重做，或走「整任务重新生成」。");
        }
    }

    // ==================== 模型产出分拣 ====================

    /**
     * 把模型输出分拣成"交给合并层的候选"，并在<b>服务层</b>先挡掉"重复回显"这一种不是越界的情形。
     *
     * <h3>越界判定口径（与设计 §3.1 逐字一致）</h3>
     * <p>对每个返回的路径 {@code p}：</p>
     * <ul>
     *   <li>{@code p ∈ 勾选集} → 采纳（内容留空或全空白按"未返回"处理，见下）；</li>
     *   <li>{@code p ∉ 勾选集} 且 {@code sha256(新内容) == 旧行.sha256} → <b>不算越界</b>，
     *       直接不往下传（只是把旧内容重复了一遍，模型什么都没改）；</li>
     *   <li>其余 → 交给 {@link GeneratedFileStore#applyRetriedFiles} 丢弃并记账（{@code extraDiscarded}）。</li>
     * </ul>
     *
     * <p><b>为什么必须按 sha256 而不是"路径不在勾选集里"判越界</b>：真实模型与 Mock 都会把
     * "本任务已有的文件"回显一遍，按路径判就会变成"用户勾 1 个却收到越界 7 个"——
     * 提示一变成噪音，用户就会连真的那次越界一起忽略。sha256 用
     * {@link GeneratedFileStore#sha256}，与提交链路、对账链路同一个方法：两处口径分叉会出现
     * "对账判 mismatched 而重做说没越界"，两条结论互相打脸。</p>
     *
     * <p><b>为什么内容为空要按"未返回"处理而不是"清空文件"</b>：合并层看到 {@code content=null}
     * 会认为"内容变了"并把正文写成 null——那等于把一个可用文件抹掉，而用户看到的是"更新了 1 个"。
     * 空内容不是一次成功的重写，按"未返回"记进 {@code missing} 才是诚实的。</p>
     *
     * @param modelFiles 模型原始输出（可空）
     * @param selected   勾选路径
     * @param rowsByPath 库内行（用于 sha256 比对）
     * @return 交给合并层的候选（勾选路径 + 真的改动了的未勾选路径）
     */
    private List<PlatformGenCoordinator.GenArtifact> sift(List<Map<String, Object>> modelFiles,
                                                          List<String> selected,
                                                          Map<String, CodeGenFile> rowsByPath) {
        List<PlatformGenCoordinator.GenArtifact> out = new ArrayList<>();
        if (modelFiles == null || modelFiles.isEmpty()) {
            log.warn("按文件重做的模型输出为空：本次将全部记为未返回");
            return out;
        }
        int echoed = 0;
        int blankSkipped = 0;
        int blankSelected = 0;
        for (Map<String, Object> entry : modelFiles) {
            String path = trimToNull(entry == null ? null : pathOf(entry));
            if (path == null) {
                // 路径为空的行在生成阶段就判过一次；走到这里说明上游改了契约，
                // 与 saveForTask 同口径：宁可少一行也不写空路径
                blankSkipped++;
                continue;
            }
            Object rawContent = entry.get("content");
            String content = rawContent == null ? null : String.valueOf(rawContent);
            boolean isSelected = selected.contains(path);
            if (content == null || content.isBlank()) {
                if (isSelected) {
                    blankSelected++;
                }
                continue;   // 见 javadoc：空内容 = 未返回，不是"清空文件"
            }
            if (!isSelected) {
                CodeGenFile old = rowsByPath.get(path);
                if (old != null && old.getSha256() != null
                        && old.getSha256().equals(GeneratedFileStore.sha256(content))) {
                    echoed++;   // 重复回显：不算越界，也不算一次修改
                    continue;
                }
                // 真的动了未勾选的文件，或凭空造了一个任务里没有的路径 → 交给合并层丢弃并记账
            }
            out.add(new PlatformGenCoordinator.GenArtifact(path, classNameOf(path), content, false,
                    textOf(entry.get("changeType"))));
        }
        if (echoed > 0 || blankSkipped > 0 || blankSelected > 0) {
            log.info("按文件重做分拣：重复回显（按未变更丢弃）={} 空路径={} 勾选但内容为空（按未返回处理）={}",
                    echoed, blankSkipped, blankSelected);
        }
        return out;
    }

    /** {@code fileName} 优先，其次 {@code path}——与 {@code ModelArtifactAdapter} 同一取值口径。 */
    private static String pathOf(Map<String, Object> entry) {
        String fileName = textOf(entry.get("fileName"));
        return fileName != null ? fileName : textOf(entry.get("path"));
    }

    /** 类名：取路径最后一段去掉扩展名。<b>仅用于日志与留痕</b>，不参与任何判定。 */
    private static String classNameOf(String path) {
        int slash = path.lastIndexOf('/');
        String name = slash >= 0 ? path.substring(slash + 1) : path;
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    // ==================== 组装上下文 ====================

    private List<AiCallContext.RetryFile> retryFilesOf(List<String> selected, Map<String, CodeGenFile> rowsByPath) {
        List<AiCallContext.RetryFile> files = new ArrayList<>(selected.size());
        for (String path : selected) {
            files.add(new AiCallContext.RetryFile(path, rowsByPath.get(path).getContent()));
        }
        return files;
    }

    /**
     * 喂给模型调用作为上下文的故事。
     *
     * <p><b>与设计 §8 的一处偏差，理由在此</b>：设计写"按任务粒度调一次、{@code story} 传
     * {@code null}"，但 {@code MockAiService} 的 legacy 产出会解引用 {@code story.getTitle()}
     * （{@code MockAiGateway} 为了算"哪个路径永不达标"必须先走一遍 legacy），传 null 直接 NPE。
     * 因此这里取需求下的第一个故事：它只进 prompt 的上下文与 Mock 的派生，
     * <b>不参与任何判定</b>（采纳/越界/缺失全靠路径与 sha256）。需求下没有故事时传 null
     * （真实网关已能处理）。</p>
     */
    private UserStory promptStoryOf(Requirement requirement) {
        List<UserStory> stories = userStoryRepository.findByRequirementId(requirement.getId());
        return stories == null || stories.isEmpty() ? null : stories.get(0);
    }

    // ==================== 失败留痕 ====================

    /**
     * 失败时只写 {@code errorMessage}，<b>状态一个字符都不动</b>。
     *
     * <p>三条必须同时成立：</p>
     * <ol>
     *   <li><b>不调 {@code markTaskFailed}</b>：那条路径会把任务标成 {@code FAILED}，
     *       而 {@code FAILED} 在本仓的语义是"这次生成没有可用产物"。重做失败时旧产物<b>完整可用</b>，
     *       标失败会让路径C 的用户以为素材没了 → 不敢导出 → 去重新生成 → 白花钱（而这笔钱正是本需求要省的）。</li>
     *   <li><b>断言要写成"与重做前逐字相同"</b>（不是"仍是 GENERATED"）：路径C 的任务原本就停在
     *       {@code FAILED}（身份阻断），所以主场景下正确的行为是 <b>FAILED 仍是 FAILED</b>。</li>
     *   <li><b>{@code file_retry_round} 不增</b>：见 {@link #retryFiles} 的 +1 位置。</li>
     * </ol>
     *
     * <p>写库本身失败也不能掩盖原始异常：原始失败才是用户要处理的问题。</p>
     */
    private void recordFailure(CodeGenTask task, RuntimeException cause) {
        String reason = cause.getMessage() == null ? cause.getClass().getSimpleName() : cause.getMessage();
        try {
            task.setErrorMessage(truncate(reason, ERROR_MESSAGE_MAX_CHARS));
            task.setUpdatedAt(Instant.now());
            codeGenTaskRepository.save(task);
        } catch (RuntimeException e) {
            log.error("写按文件重做的失败原因时再次出错（原始异常将被继续抛出）：taskId={} cause={}",
                    task.getId(), reason, e);
        }
    }

    // ==================== 审计 ====================

    /**
     * 审计记<b>事实</b>：勾了哪些路径、四个数、轮次、结果。
     *
     * <p>只写"文件级重做完成"是没用的：一个月后有人要回答"那几个文件到底被改了什么、模型还想改
     * 哪些被丢掉了"，唯一能查的就是这一条。所以 {@code paths} 与 {@code extraDiscarded}
     * 都按清单落库，不是只给个数。</p>
     *
     * <p>{@code stageFrom} 与 {@code stageTo} 都填任务当前状态：本操作<b>不改任务状态</b>，
     * 这两个字段相等本身就是那条事实的留痕。</p>
     */
    private void auditSuccess(Long requirementId, Long operatorId, String operatorName, CodeGenTask task,
                              List<String> selected, GeneratedFileStore.MergeReport report,
                              String result, int round, String reason) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskId", String.valueOf(task.getId()));
        detail.put("paths", selected);
        detail.put("updated", report.updated());
        detail.put("unchanged", report.unchanged());
        detail.put("extraDiscarded", report.extraDiscardedPaths());
        detail.put("missing", report.missingPaths());
        detail.put("round", round);
        detail.put("result", result);
        if (reason != null && !reason.isBlank()) {
            detail.put("reason", truncate(reason.trim(), 500));
        }
        String status = task.getStatus() == null ? null : task.getStatus().name();
        try {
            // 独立事务：合并（REQUIRES_NEW）已提交，留痕不能长在外层任何会回滚的事务上
            auditLogService.logRequiresNew(requirementId, operatorId, operatorName,
                    "CODEGEN_FILE_RETRY", status, status, detail);
        } catch (RuntimeException e) {
            // 审计写失败不能让一个已经成功合并的重做变成 500：用户手上的产物是真的
            log.error("写按文件重做审计失败（重做本身已完成）：taskId={} result={}", task.getId(), result, e);
        }
    }

    private void auditFailure(Long requirementId, Long operatorId, String operatorName, Long taskId,
                              List<String> selected, RuntimeException cause) {
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("taskId", String.valueOf(taskId));
        detail.put("paths", selected);
        detail.put("result", FileRetryVO.FAILED);
        detail.put("error", truncate(cause.getMessage() == null ? cause.getClass().getSimpleName()
                : cause.getMessage(), 500));
        detail.put("note", "模型调用失败，产物未改动，任务状态未改变");
        try {
            auditLogService.logRequiresNew(requirementId, operatorId, operatorName,
                    "CODEGEN_FILE_RETRY", null, null, detail);
        } catch (RuntimeException e) {
            log.error("写按文件重做失败审计时再次出错：taskId={}", taskId, e);
        }
    }

    // ==================== 小工具 ====================

    private static int currentRetryRound(CodeGenTask task) {
        return task.getFileRetryRound() == null ? 0 : task.getFileRetryRound();
    }

    /** 路径归一：去首尾空格、丢空白、去重（保持原顺序）——与合并层同一口径。 */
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

    private static String textOf(Object v) {
        return v == null ? null : trimToNull(String.valueOf(v));
    }

    /**
     * 越界清单落列：{@code 、}分隔，超列宽时截断并写「等 N 个」。
     *
     * <p>不截断会在 MySQL 严格模式下直接抛错——让一次<b>已经成功</b>的重做因为"记账太长"而失败。
     * 一条都没有时写空串而不是 null：让"记录了、一条都没有"与"没记录"可区分（V46 的口径）。</p>
     */
    private static String extraFilesColumn(List<String> paths) {
        if (paths == null || paths.isEmpty()) {
            return "";
        }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < paths.size(); i++) {
            String next = (sb.length() == 0 ? "" : "、") + paths.get(i);
            int remaining = paths.size() - i;
            String suffix = "等 " + paths.size() + " 个";
            if (sb.length() + next.length() + suffix.length() > EXTRA_FILES_MAX_CHARS) {
                // 截断后必须写清"还有几个"，否则读的人会以为清单是完整的
                sb.append("等 ").append(remaining).append(" 个");
                return truncate(sb.toString(), EXTRA_FILES_MAX_CHARS);
            }
            sb.append(next);
        }
        return sb.toString();
    }

    private static String truncate(String s, int max) {
        if (s == null) {
            return null;
        }
        return s.length() <= max ? s : s.substring(0, max);
    }
}
