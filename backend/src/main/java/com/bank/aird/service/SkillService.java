package com.bank.aird.service;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.Skill;
import com.bank.aird.entity.SkillVersion;
import com.bank.aird.enums.SkillStageEnum;
import com.bank.aird.repository.SkillExecutionLogRepository;
import com.bank.aird.repository.SkillRepository;
import com.bank.aird.repository.SkillVersionRepository;
import com.bank.aird.service.skill.SkillContentHash;
import com.bank.aird.service.skill.SkillManifest;
import com.fasterxml.jackson.core.type.TypeReference;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Skill 管理服务：按 11 阶段分组 / 上传（SKILL.md 解析）/ 增删改 / 设默认（同组唯一）/
 * 改绑定阶段（下拉+拖拽）/ 删除引用校验。存储按 OBS 抽象（默认本地磁盘 skills/{code}/{version}/）。
 */
@Service
public class SkillService {

    private final SkillRepository skillRepository;
    private final SkillVersionRepository skillVersionRepository;
    private final SkillExecutionLogRepository executionLogRepository;
    private final com.bank.aird.config.StorageService storageService;
    private final AuditLogService auditLogService;
    private final IdGenerator idGenerator;

    public SkillService(SkillRepository skillRepository,
                        SkillVersionRepository skillVersionRepository,
                        SkillExecutionLogRepository executionLogRepository,
                        com.bank.aird.config.StorageService storageService,
                        AuditLogService auditLogService,
                        IdGenerator idGenerator) {
        this.skillRepository = skillRepository;
        this.skillVersionRepository = skillVersionRepository;
        this.executionLogRepository = executionLogRepository;
        this.storageService = storageService;
        this.auditLogService = auditLogService;
        this.idGenerator = idGenerator;
    }

    /** 按 11 阶段分组返回（每组标出唯一默认启用 Skill）。 */
    public List<Map<String, Object>> listGroupByStage() {
        List<Map<String, Object>> groups = new ArrayList<>();
        for (SkillStageEnum stage : SkillStageEnum.values()) {
            List<Skill> skills = skillRepository.findByStageOrderBySortAsc(stage);
            Map<String, Object> group = new LinkedHashMap<>();
            group.put("stage", stage.name());
            group.put("stageName", stage.getLabel());
            group.put("stageOrder", stage.getOrder());
            group.put("kind", stage.getKind());
            Skill defaultSkill = skills.stream().filter(s -> Boolean.TRUE.equals(s.getIsDefault()))
                    .findFirst().orElse(null);
            group.put("defaultSkillCode", defaultSkill == null ? null : defaultSkill.getSkillCode());
            group.put("skills", skills.stream().map(this::toVO).toList());
            groups.add(group);
        }
        return groups;
    }

    /** 时间戳输出格式：Skill 管理页「更新时间」列直接展示（yyyy-MM-dd HH:mm:ss）。 */
    private static final DateTimeFormatter TIME_FORMATTER =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /**
     * 时间格式化（Instant → 服务器本地时区的 yyyy-MM-dd HH:mm:ss）。
     *
     * @param instant 时刻，可为 null（历史数据未回填时）
     * @return 格式化字符串；null 入参返回 null，由前端按 '-' 展示（不伪造数据）
     */
    private static String formatTime(Instant instant) {
        return instant == null ? null : TIME_FORMATTER.withZone(ZoneId.systemDefault()).format(instant);
    }

    public Map<String, Object> toVO(Skill s) {
        Map<String, Object> vo = new LinkedHashMap<>();
        vo.put("id", s.getId());
        vo.put("skillCode", s.getSkillCode());
        vo.put("name", s.getName());
        vo.put("description", s.getDescription());
        vo.put("stage", s.getStage());
        vo.put("stageName", s.getStage().getLabel());
        vo.put("defaultVersion", s.getDefaultVersion());
        vo.put("latestVersion", s.getLatestVersion());
        vo.put("enabled", s.getEnabled());
        vo.put("builtin", s.getBuiltin());
        vo.put("isDefault", s.getIsDefault());
        vo.put("sort", s.getSort());
        vo.put("owner", s.getOwner());
        // V14：时间戳（前端 SkillManage 优先取 updatedAt，缺失才降级显示 '-'）
        vo.put("createdAt", formatTime(s.getCreatedAt()));
        vo.put("updatedAt", formatTime(s.getUpdatedAt()));
        vo.put("versionCount", skillVersionRepository.findBySkillIdOrderByIdDesc(s.getId()).size());
        return vo;
    }

    /**
     * 上传 Markdown 技能包（SKILL.md：YAML front-matter + Prompt 模板正文）。
     *
     * <p>front-matter 约定：name / description / stage / version，外加能力清单
     * （provides / outputs 必填，requires / inputs / apiRange 选填，见 {@link SkillManifest}）。</p>
     *
     * <p><b>顺序是有意的：parse → validate → stage → 查重 → 落库</b>。校验必须早于任何写操作，
     * 否则「400 但库里留下空壳 Skill」——用户重试撞 409「编码已存在」，而那条脏数据没有任何
     * 界面能解释它从哪来。</p>
     */
    @Transactional
    public Skill upload(String skillCode, String markdown, String stageOverride, String owner) {
        SkillManifest manifest = SkillManifest.parse(markdown);
        // 能力清单校验：provides / outputs 缺失或不是列表 → 400（在任何写库/写存储之前）
        SkillManifest.validate(manifest);
        String stageName = stageOverride != null ? stageOverride : manifest.scalar("stage");
        SkillStageEnum stage;
        try {
            stage = SkillStageEnum.valueOf(stageName);
        } catch (Exception e) {
            throw new BusinessException(400, "SKILL.md 未声明合法绑定阶段（stage），可选 11 阶段枚举");
        }
        if (skillRepository.existsBySkillCode(skillCode)) {
            throw BusinessException.conflict("Skill 编码已存在：" + skillCode);
        }
        String version = defaultIfBlank(manifest.scalar("version"), "1.0.0");
        Skill skill = new Skill();
        skill.setId(idGenerator.nextId());
        skill.setSkillCode(skillCode);
        skill.setName(defaultIfBlank(manifest.scalar("name"), skillCode));
        skill.setDescription(defaultIfBlank(manifest.scalar("description"), ""));
        skill.setStage(stage);
        skill.setDefaultVersion(version);
        skill.setLatestVersion(version);
        skill.setObsPrefix("skills/" + skillCode + "/" + version + "/");
        skill.setEnabled(true);
        skill.setBuiltin(false);
        skill.setIsDefault(false);
        skill.setSort(skillRepository.findByStageOrderBySortAsc(stage).size());
        skill.setOwner(owner);
        // 首次落库：显式打点（与实体 @PrePersist 幂等，保证接口返回的 VO 即有更新时间）
        Instant now = Instant.now();
        skill.setCreatedAt(now);
        skill.setUpdatedAt(now);
        skillRepository.save(skill);
        // 存储 SKILL.md 到对象存储抽象（默认本地磁盘）
        String objectKey = "skills/" + skillCode + "/" + version + "/SKILL.md";
        storageService.store(markdown.getBytes(java.nio.charset.StandardCharsets.UTF_8), objectKey);
        saveVersion(skill, version, markdown, manifest, objectKey);
        return skill;
    }

    /** null/空白兜底（front-matter 里 {@code name:} 留空是常态，不能把空串写进库）。 */
    private static String defaultIfBlank(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }

    private void saveVersion(Skill skill, String version, String markdown,
                             SkillManifest manifest, String objectKey) {
        SkillVersion sv = new SkillVersion();
        sv.setId(idGenerator.nextId());
        sv.setSkillId(skill.getId());
        sv.setVersion(version);
        sv.setStatus("ENABLED");
        sv.setObsObjectKey(objectKey);
        // 存**完整结构化**清单（标量 + 列表 + 嵌套映射）：详情页要按「提供能力/输出/依赖」分组展示，
        // 只存平铺标量的话前端拿不到 provides/outputs，只能把原始 YAML 糊在屏幕上。
        sv.setFrontMatterJson(com.bank.aird.common.JsonUtil.toJson(manifest.raw()));
        sv.setPromptTemplate(stripFrontMatter(markdown));
        // 档案指纹：上传原件（含 front-matter）的哈希，只作备查，不参与执行期比对
        sv.setContentSha256(SkillContentHash.sha256(markdown));
        // 校验基线：可执行正文的哈希。与上面一个是**两份不同字节**的哈希，
        // 执行时读的是这一列（PromptAssembler 用它对 promptTemplate 重算比对）。
        // 漏写这一行的后果没有报错：该版本从此被当作"未记录基线"永远放过校验。
        sv.setTemplateSha256(SkillContentHash.sha256(sv.getPromptTemplate()));
        skillVersionRepository.save(sv);
    }

    /**
     * 极简 front-matter 解析（保留 public 签名：返回<b>标量视图</b> Map&lt;String,String&gt;）。
     *
     * <p>实现委托给 {@link SkillManifest}，避免仓库里存在两份解析逻辑——两份逻辑迟早对不上，
     * 那种不一致只会在「上传成功但详情页空白」时暴露。</p>
     */
    public Map<String, String> parseFrontMatter(String markdown) {
        Map<String, String> meta = new LinkedHashMap<>();
        for (Map.Entry<String, Object> entry : SkillManifest.parse(markdown).raw().entrySet()) {
            if (entry.getValue() instanceof String scalar) {
                meta.put(entry.getKey(), scalar);
            } else {
                meta.put(entry.getKey(), com.bank.aird.common.JsonUtil.toJson(entry.getValue()));
            }
        }
        return meta;
    }

    /**
     * 去掉 front-matter，只留 Prompt 正文。
     *
     * <p>开头若有 UTF-8 BOM（{@code \uFEFF}）先剥掉：不剥的话 {@code startsWith("---")} 为 false，
     * 整段 front-matter 会被当成提示词发给模型——上传是成功的，但模型从此看到一堆
     * {@code name: / provides:} 元数据。这与 {@link SkillManifest#parse} 里剥 BOM 是同一个原因。</p>
     */
    private String stripFrontMatter(String markdown) {
        if (markdown == null) {
            return null;
        }
        String text = markdown.startsWith("\uFEFF") ? markdown.substring(1) : markdown;
        if (!text.startsWith("---")) {
            return text;
        }
        int end = text.indexOf("\n---", 3);
        return end < 0 ? text : text.substring(end + 4).trim();
    }

    @Transactional
    public Skill updateMeta(Long id, String name, String description, String owner) {
        Skill skill = getOrThrow(id);
        if (name != null) skill.setName(name);
        if (description != null) skill.setDescription(description);
        if (owner != null) skill.setOwner(owner);
        // 修改名称/描述/负责人 → 显式打点（@PreUpdate 亦会刷新，二者幂等）
        skill.setUpdatedAt(Instant.now());
        return skillRepository.save(skill);
    }

    /** 设为默认（同阶段唯一：事务内将其他置 false）。 */
    @Transactional
    public Skill setDefault(Long id, Long operatorId, String operatorName) {
        Skill skill = getOrThrow(id);
        if (!Boolean.TRUE.equals(skill.getEnabled())) {
            throw new BusinessException(400, "已停用的 Skill 不可设为默认");
        }
        List<Skill> sameStage = skillRepository.findByStageOrderBySortAsc(skill.getStage());
        for (Skill s : sameStage) {
            if (!s.getId().equals(id) && Boolean.TRUE.equals(s.getIsDefault())) {
                s.setIsDefault(false);
                // 取消原默认 → 同样是一次变更，刷新其更新时间
                s.setUpdatedAt(Instant.now());
                skillRepository.save(s);
            }
        }
        skill.setIsDefault(true);
        // 设/取消默认 → 刷新更新时间
        skill.setUpdatedAt(Instant.now());
        Skill saved = skillRepository.save(skill);
        auditLogService.log(null, operatorId, operatorName, "SKILL_SET_DEFAULT",
                null, null, Map.of("skillCode", skill.getSkillCode(), "stage", skill.getStage().name()));
        return saved;
    }

    /** 启停（停用默认 Skill 需先换默认）。 */
    @Transactional
    public Skill setEnabled(Long id, boolean enabled) {
        Skill skill = getOrThrow(id);
        if (!enabled && Boolean.TRUE.equals(skill.getIsDefault())) {
            throw new BusinessException(400, "该 Skill 是阶段「" + skill.getStage().getLabel()
                    + "」的默认启用 Skill，请先将其他 Skill 设为默认");
        }
        skill.setEnabled(enabled);
        // 启用/停用 → 刷新更新时间
        skill.setUpdatedAt(Instant.now());
        return skillRepository.save(skill);
    }

    /**
     * 修改绑定阶段（表单下拉 / 拖拽）。
     * 冲突处理：目标阶段已有默认 Skill 时，若当前 Skill 是默认 → 拒绝自动覆盖（须先取消默认或显式指定并存）。
     */
    @Transactional
    public Skill rebindStage(Long id, String targetStage, boolean makeDefault,
                             Long operatorId, String operatorName) {
        Skill skill = getOrThrow(id);
        SkillStageEnum target;
        try {
            target = SkillStageEnum.valueOf(targetStage);
        } catch (Exception e) {
            throw new BusinessException(400, "非法目标阶段: " + targetStage);
        }
        if (target == skill.getStage()) {
            return skill;
        }
        boolean targetHasDefault = skillRepository.findByStageAndIsDefaultTrue(target).isPresent();
        if (Boolean.TRUE.equals(skill.getIsDefault()) && !makeDefault) {
            // 原默认 Skill 移走：原阶段将没有默认，需显式确认（makeDefault=false 表示并存为非默认）
            skill.setIsDefault(false);
        }
        if (makeDefault && targetHasDefault) {
            throw BusinessException.conflict("目标阶段「" + target.getLabel()
                    + "」已存在默认启用 Skill，同一阶段仅允许一个默认；请先手动切换默认");
        }
        String from = skill.getStage().name();
        skill.setStage(target);
        skill.setSort(skillRepository.findByStageOrderBySortAsc(target).size());
        if (makeDefault) {
            skill.setIsDefault(true);
        }
        // 改绑阶段 → 刷新更新时间
        skill.setUpdatedAt(Instant.now());
        Skill saved = skillRepository.save(skill);
        auditLogService.log(null, operatorId, operatorName, "SKILL_REBIND_STAGE",
                from, target.name(), Map.of("skillCode", skill.getSkillCode(), "makeDefault", makeDefault));
        return saved;
    }

    /** 同阶段内拖拽排序。 */
    @Transactional
    public void reorder(String stage, List<Long> orderedSkillIds) {
        for (int i = 0; i < orderedSkillIds.size(); i++) {
            Skill skill = getOrThrow(orderedSkillIds.get(i));
            skill.setSort(i);
            // 排序变更 → 刷新更新时间
            skill.setUpdatedAt(Instant.now());
            skillRepository.save(skill);
        }
    }

    /** 删除（引用校验：默认/被流程执行引用 → 409）。 */
    @Transactional
    public void delete(Long id) {
        Skill skill = getOrThrow(id);
        if (Boolean.TRUE.equals(skill.getIsDefault())) {
            throw BusinessException.conflict("该 Skill 是阶段「" + skill.getStage().getLabel()
                    + "」的默认启用 Skill，已被流程引用，无法删除；请先设置其他默认 Skill");
        }
        List<SkillVersion> versions = skillVersionRepository.findBySkillIdOrderByIdDesc(id);
        for (SkillVersion v : versions) {
            if (executionLogRepository.existsBySkillVersionId(v.getId())) {
                throw BusinessException.conflict("该 Skill 存在历史执行记录（被流程引用），无法删除；可改为停用");
            }
        }
        skillVersionRepository.deleteAll(versions);
        skillRepository.delete(skill);
    }

    /**
     * 版本列表（详情抽屉）：{@code manifest} 为结构化清单，{@code frontMatter} 保留原字符串形态。
     *
     * <p>两个字段并存不是冗余：新前端按 {@code manifest} 分组展示（提供能力/输出/依赖），
     * {@code frontMatter} 是历史数据的兼容位——内置 Skill 是种子直接播种的，
     * 没有清单可展示，它们的 {@code frontMatterJson} 只是老的平铺标量。</p>
     *
     * <p>{@code templateSha256} 供管理页版本卡片的「内容指纹」行使用：装配期校验只拦得住
     * 「正文被改」，但管理员打开详情页时看不到任何线索——既不告知这条版本有没有采集过基线，
     * 也不给出一个可肉眼比对的短指纹，报错 422 之后无从核对。空值语义是「未采集基线」
     * （内置种子 / V48 之前落库的历史版本），前端据此显示「未记录」，不得当成校验通过。</p>
     */
    public List<Map<String, Object>> versionsOf(Long id) {
        return skillVersionRepository.findBySkillIdOrderByIdDesc(id).stream().map(v -> {
            Map<String, Object> vo = new LinkedHashMap<String, Object>();
            vo.put("id", v.getId());
            vo.put("version", v.getVersion());
            vo.put("status", v.getStatus());
            vo.put("frontMatter", v.getFrontMatterJson());
            vo.put("manifest", parseManifestJson(v.getFrontMatterJson()));
            vo.put("promptTemplate", v.getPromptTemplate());
            vo.put("contentSha256", v.getContentSha256());
            vo.put("templateSha256", v.getTemplateSha256());
            return vo;
        }).toList();
    }

    /** 只接受 JSON 对象：历史/异常数据（非对象或解析失败）一律给 null，前端按「未声明清单」降级。 */
    private static Map<String, Object> parseManifestJson(String json) {
        return com.bank.aird.common.JsonUtil.fromJson(json, new TypeReference<Map<String, Object>>() {
        });
    }

    /**
     * 重建内容基线（P0-2b）：把当前库里的正文重新认定为合法版本，解开 422 死路。
     *
     * <h3>为什么必须有这个动作</h3>
     * <p>V48 的 A4 会在装配前比对 {@code template_sha256}，不一致就抛 422。拦截是对的，
     * 但在此之前<b>产品里没有任何动作能把基线更新成当前内容</b>——管理员只能直接改库。
     * 这个方法是那条死路唯一的出口。</p>
     *
     * <h3>为什么它是显式的、而不是"发现不一致就自动重算"</h3>
     * <p>自动重算等于把篡改洗白：改一次库、重启一次就合法了，A4 会退化成自动洗白机。
     * 所以本方法<b>只会被这一个端点调用</b>，不得被启动流程、上传流程或任何定时任务调用
     * （{@link com.bank.aird.service.skill.SkillBaselineBackfill} 只处理 {@code templateSha256} 为 null 的历史行，
     * 那与"已被改过的行"是两件事，别合并）。</p>
     *
     * <h3>审计口径</h3>
     * <p>必须记<b>旧哈希</b>。只记新值等于"证明改后是什么、证明不了改前是什么"，
     * 出事时无法回答"被改掉的那一版长什么样"。</p>
     *
     * <h3>幂等</h3>
     * <p>基线已等于当前正文时不产生任何写入、不写审计，返回 {@code changed=false}。
     * 这样重复点击不会在审计里刷出一串"改了但没改"的记录。</p>
     *
     * @return 含 {@code previousSha256} / {@code templateSha256} / {@code changed} 的结果
     */
    @Transactional
    public Map<String, Object> rebaseline(Long skillId, Long versionId, Long operatorId, String operatorName) {
        getOrThrow(skillId);
        SkillVersion version = skillVersionRepository.findById(versionId)
                .orElseThrow(() -> BusinessException.notFound("Skill 版本不存在: " + versionId));
        // 版本必须属于该 Skill：url 上两个 id 各自合法但不相配时，不能顺手签掉别人的版本
        if (!version.getSkillId().equals(skillId)) {
            throw BusinessException.notFound(
                    "Skill 版本不存在: " + versionId + "（该版本不属于 Skill " + skillId + "）");
        }

        String body = version.getPromptTemplate();
        if (body == null || body.isBlank()) {
            // 空正文交给装配层报更具体的错：那里知道"哪个阶段缺模板"，这里抢答只会给一句更差的提示
            throw BusinessException.badRequest(
                    "该版本正文为空，无法重建基线；请重新上传一份带正文的 SKILL.md");
        }

        String previous = version.getTemplateSha256();
        String current = SkillContentHash.sha256(body);
        boolean changed = previous == null || !previous.equals(current);

        Map<String, Object> vo = new LinkedHashMap<String, Object>();
        vo.put("skillId", skillId);
        vo.put("versionId", versionId);
        vo.put("version", version.getVersion());
        vo.put("previousSha256", previous);
        vo.put("templateSha256", current);
        vo.put("changed", changed);
        if (!changed) {
            // 已经是当前正文：不写入、不审计。重复点击不该在审计里留下噪音。
            return vo;
        }

        version.setTemplateSha256(current);
        skillVersionRepository.save(version);

        // 审计必须带旧值：记旧哈希才能在事后证明"改前是什么"，只记新值等于没记。
        Map<String, Object> detail = new LinkedHashMap<String, Object>();
        detail.put("skillId", skillId);
        detail.put("versionId", versionId);
        detail.put("version", version.getVersion());
        detail.put("previousSha256", previous);
        detail.put("newSha256", current);
        auditLogService.log(null, operatorId, operatorName, "SKILL_REBASELINE",
                null, null, detail);
        return vo;
    }

    /**
     * 给已有 Skill 追加一个版本（A7 的前置：没有第二个版本，「换版」就无从谈起）。
     *
     * <h3>为什么必须补这个入口</h3>
     * <p>{@link #upload} 对已存在的 skillCode 一律 409（{@code existsBySkillCode}），而它是产品里
     * <b>唯一</b>能新增版本的地方。于是每条 Skill 永远只有 v1.0.0 —— 换版没有可换的对象，
     * 「固定版本被停用 → 阻断」这个场景在真实数据上根本造不出来。真机核对时 11 条 Skill
     * 全部 {@code cnt=1}，这不是配置问题，是缺入口。</p>
     *
     * <h3>刻意不动 defaultVersion</h3>
     * <p>上传一个新版本<b>不等于</b>让它立刻生效。提示词直接决定生成结果，若上传即上线，
     * 用户没有任何机会在新版本生效前核对它——而 A7 的价值恰恰是「换版需确认」。
     * 所以这里只更新 {@code latestVersion}，默认版本必须由 {@link #setDefaultVersion} 显式切换。</p>
     *
     * <h3>版本号必须由 SKILL.md 声明</h3>
     * <p>不像 {@link #upload} 可以兜底成 1.0.0：追加时兜底必然撞上已有版本，给出的 409
     * 会让人以为是"上传失败"而不是"你没改版本号"。</p>
     */
    @Transactional
    public Map<String, Object> addVersion(Long skillId, String markdown, Long operatorId, String operatorName) {
        Skill skill = getOrThrow(skillId);
        SkillManifest manifest = SkillManifest.parse(markdown);
        SkillManifest.validate(manifest);

        String version = manifest.scalar("version");
        if (version == null || version.isBlank()) {
            throw BusinessException.badRequest("SKILL.md 的 front-matter 必须声明 version（如 version: 1.1.0）。"
                    + "追加版本不接受默认版本号，否则会和已有版本撞上");
        }
        List<SkillVersion> existing = skillVersionRepository.findBySkillIdOrderByIdDesc(skillId);
        if (existing.stream().anyMatch(v -> version.equals(v.getVersion()))) {
            throw BusinessException.conflict("「" + skill.getName() + "」已有版本 v" + version
                    + "，请改用新的版本号");
        }

        // 追加版本不改变 Skill 的绑定阶段（那是「移动分组」的职责）。
        // 若 SKILL.md 里写了别的阶段，拒绝而不是静默忽略——否则用户以为自己改成功了。
        String declaredStage = manifest.scalar("stage");
        if (declaredStage != null && !declaredStage.isBlank()
                && !declaredStage.equals(skill.getStage().name())) {
            throw BusinessException.badRequest("SKILL.md 声明的阶段是 " + declaredStage
                    + "，而这条 Skill 绑定在「" + skill.getStage().getLabel()
                    + "」。追加版本不改绑定阶段；如需改阶段，请用「移动分组」");
        }

        String objectKey = "skills/" + skill.getSkillCode() + "/" + version + "/SKILL.md";
        storageService.store(markdown.getBytes(java.nio.charset.StandardCharsets.UTF_8), objectKey);
        saveVersion(skill, version, markdown, manifest, objectKey);

        String previousDefault = skill.getDefaultVersion();
        skill.setLatestVersion(version);
        skill.setObsPrefix("skills/" + skill.getSkillCode() + "/" + version + "/");
        skill.setUpdatedAt(Instant.now());
        skillRepository.save(skill);

        Map<String, Object> detail = new LinkedHashMap<String, Object>();
        detail.put("skillId", skillId);
        detail.put("version", version);
        detail.put("defaultVersion", previousDefault);
        auditLogService.log(null, operatorId, operatorName, "SKILL_VERSION_ADD", null, null, detail);

        Map<String, Object> vo = new LinkedHashMap<String, Object>();
        vo.put("skillId", skillId);
        vo.put("version", version);
        vo.put("latestVersion", skill.getLatestVersion());
        vo.put("defaultVersion", previousDefault);
        // 恒 false，但显式返回：前端据此说"新版本还没生效，需换版"，而不是让用户猜
        vo.put("defaultChanged", false);
        return vo;
    }

    /**
     * 版本启停（A7 的前置能力）。
     *
     * <h3>为什么允许停用「正被 defaultVersion 指向」的版本</h3>
     * <p>A7 的场景定义就是「固定版本被停用 → 阻断」。若在这里禁止，这个场景永远造不出来，
     * 那条判据也就永远验不到。停用后下一次装配会<b>明确阻断</b>并给出「换版 / 恢复版本」两个动作——
     * 这才是 A7 要的形态，而不是"可能用不了，所以不许停"。</p>
     *
     * <h3>为什么禁止停用最后一个启用版本</h3>
     * <p>{@code PromptAssembler#resolveVersion} 在没有任何 ENABLED 版本时抛的是
     * 「没有启用中的版本」——那不是 A7 的文案，用户会撞进一个更含糊的错误里，
     * 而且提示里不会出现"是你刚才停掉的"这层因果。所以在这一层提前拦住，
     * 让错误发生在操作当下、由操作者本人承担。</p>
     *
     * <h3>幂等</h3>
     * <p>状态已经是目标值时只回读、不写入、不写审计——重复点击不该在审计里刷出"改了但没改"。</p>
     *
     * @return {@code blockedNextRun=true} 表示被停用的正是默认版本，下一次装配会阻断
     */
    @Transactional
    public Map<String, Object> setVersionStatus(Long skillId, Long versionId, boolean enabled,
                                                Long operatorId, String operatorName) {
        Skill skill = getOrThrow(skillId);
        SkillVersion version = requireVersionOfSkill(skillId, versionId);
        String target = enabled ? "ENABLED" : "DISABLED";

        if (target.equals(version.getStatus())) {
            return versionStatusVO(skill, version, false);
        }

        if (!enabled) {
            long enabledCount = skillVersionRepository.findBySkillIdOrderByIdDesc(skillId).stream()
                    .filter(v -> "ENABLED".equals(v.getStatus()))
                    .count();
            if (enabledCount <= 1) {
                throw BusinessException.conflict("「" + skill.getName()
                        + "」只剩这一个启用版本，停用后该阶段将没有可用版本；"
                        + "请先启用或上传其他版本，再来停用它");
            }
        }

        String previous = version.getStatus();
        version.setStatus(target);
        skillVersionRepository.save(version);

        Map<String, Object> vo = versionStatusVO(skill, version, true);
        Map<String, Object> detail = new LinkedHashMap<String, Object>();
        detail.put("skillId", skillId);
        detail.put("versionId", versionId);
        detail.put("version", version.getVersion());
        detail.put("from", previous);
        detail.put("to", target);
        detail.put("blockedNextRun", vo.get("blockedNextRun"));
        auditLogService.log(null, operatorId, operatorName, "SKILL_VERSION_STATUS", null, null, detail);
        return vo;
    }

    /**
     * 换版：把这条 Skill 的默认版本切到另一个已启用的版本（A7 的「换版需确认」）。
     *
     * <h3>为什么这个动作必须存在</h3>
     * <p>{@code skill.default_version} 原本只有两处会写：初始化种子，以及
     * <b>上传新版本</b>（{@code upload} 会把它和新版本号一起改掉）。于是"上传 v2 之后想用回 v1"
     * 在产品里做不到，只能改库。这跟 P0-2b 之前"422 只能改库"是同一类问题——
     * 区别在于那个是拒绝执行（看得见），这个是静默改道（看不见）。</p>
     *
     * <h3>为什么只能换到 ENABLED 版本</h3>
     * <p>换到一个 DISABLED 版本等于当场把下一次装配打断。用户既然要换，就该换到能用的那条；
     * 想用回被停用的版本，正确路径是「恢复版本」而不是「换版」，两条路各有各的语义。</p>
     */
    @Transactional
    public Map<String, Object> setDefaultVersion(Long skillId, String version,
                                                 Long operatorId, String operatorName) {
        Skill skill = getOrThrow(skillId);
        if (version == null || version.isBlank()) {
            throw BusinessException.badRequest("请指定要切换到的版本号");
        }
        SkillVersion target = skillVersionRepository.findBySkillIdOrderByIdDesc(skillId).stream()
                .filter(v -> version.equals(v.getVersion()))
                .findFirst()
                .orElseThrow(() -> BusinessException.conflict("「" + skill.getName() + "」没有版本 "
                        + version + "，请刷新页面后从现有版本中选择"));

        if (!"ENABLED".equals(target.getStatus())) {
            throw BusinessException.conflict("版本 v" + version
                    + " 当前已停用，不能设为默认；若要继续使用它，请先【恢复版本】");
        }

        String previous = skill.getDefaultVersion();
        boolean changed = !target.getVersion().equals(previous);

        Map<String, Object> vo = new LinkedHashMap<String, Object>();
        vo.put("skillId", skillId);
        vo.put("previousVersion", previous);
        vo.put("defaultVersion", target.getVersion());
        vo.put("changed", changed);
        if (!changed) {
            // 已经是这个版本：不写入、不审计。与 rebaseline 的幂等口径一致。
            return vo;
        }

        skill.setDefaultVersion(target.getVersion());
        skill.setUpdatedAt(Instant.now());
        skillRepository.save(skill);

        Map<String, Object> detail = new LinkedHashMap<String, Object>();
        detail.put("skillId", skillId);
        detail.put("from", previous);
        detail.put("to", target.getVersion());
        auditLogService.log(null, operatorId, operatorName, "SKILL_DEFAULT_VERSION", null, null, detail);
        return vo;
    }

    /** 版本必须属于该 Skill：url 上两个 id 各自合法但不相配时，不能顺手改掉别人的版本。 */
    private SkillVersion requireVersionOfSkill(Long skillId, Long versionId) {
        SkillVersion version = skillVersionRepository.findById(versionId)
                .orElseThrow(() -> BusinessException.notFound("Skill 版本不存在: " + versionId));
        if (!version.getSkillId().equals(skillId)) {
            throw BusinessException.notFound(
                    "Skill 版本不存在: " + versionId + "（该版本不属于 Skill " + skillId + "）");
        }
        return version;
    }

    /**
     * 版本状态回执。
     *
     * <p>{@code blockedNextRun} 只在"停用的正是默认版本"时为 true。它存在的意义是让操作者在
     * <b>点下按钮的那一刻</b>就知道后果，而不是等到下一个需求跑挂才发现。这不是警告语气问题，
     * 是"停用成功"与"停用后阶段立刻不可用"必须同时被看见。</p>
     */
    private Map<String, Object> versionStatusVO(Skill skill, SkillVersion version, boolean wrote) {
        Map<String, Object> vo = new LinkedHashMap<String, Object>();
        vo.put("skillId", skill.getId());
        vo.put("versionId", version.getId());
        vo.put("version", version.getVersion());
        vo.put("status", version.getStatus());
        vo.put("changed", wrote);
        boolean blocked = !"ENABLED".equals(version.getStatus())
                && version.getVersion().equals(skill.getDefaultVersion());
        vo.put("blockedNextRun", blocked);
        return vo;
    }

    public Skill getOrThrow(Long id) {
        return skillRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("Skill 不存在: " + id));
    }
}
