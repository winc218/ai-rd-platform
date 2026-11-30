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

    public Skill getOrThrow(Long id) {
        return skillRepository.findById(id)
                .orElseThrow(() -> BusinessException.notFound("Skill 不存在: " + id));
    }
}
