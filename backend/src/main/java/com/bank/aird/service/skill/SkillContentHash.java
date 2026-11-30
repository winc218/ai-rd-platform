package com.bank.aird.service.skill;

import com.bank.aird.ai.SkillIntegrityException;
import com.bank.aird.entity.SkillVersion;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;

/**
 * Skill 正文的哈希口径与完整性校验（P0-2 / A4）。
 *
 * <h3>口径：<b>以库为准</b></h3>
 * <p>执行链路只读库里的 {@code skill_version.prompt_template}，因此这里校验的也只有它：
 * 库里的正文是否被绕过界面改动过。对象存储（{@code obs_object_key} 指向的 SKILL.md）视为
 * <b>归档</b>——执行时不读它，所以"存储里的文件被改"不会阻断执行。这是有意的：存储故障
 * （挂载掉线、对象被误删）不该让生成链路停线；而真正会被喂给模型的那段文字，必须在库里被守住。</p>
 *
 * <h3>为什么哈希对象是 promptTemplate，而不是完整 SKILL.md</h3>
 * <p>{@code content_sha256} 存的是完整 SKILL.md（含 front-matter）的哈希，而执行时读的是剥掉
 * front-matter 的正文——两者不是同一份字节。拿 {@code content_sha256} 在运行时重算比对，
 * 结果是<b>每一个 Skill 都被判成篡改</b>。所以基线单独落在 {@code template_sha256} 上，
 * 与 {@link #sha256(String)} 对同一段文本求值。</p>
 *
 * <h3>为什么不校验 front-matter</h3>
 * <p>清单是展示用元数据（能力/产物/依赖），不参与任何一次模型调用。把它的变更也判成篡改，
 * 会让"补一个 provides 项"这类正常运营动作直接阻断执行。</p>
 */
public final class SkillContentHash {

    private SkillContentHash() {
    }

    /**
     * 文本的 SHA-256（UTF-8 编码，小写 hex，定长 64）。
     *
     * <p><b>实现从 {@code SkillService} 的私有方法原样搬来，一个字节都不许改</b>：
     * 存量版本里已经落库的哈希都是用这段实现算出来的，改编码或改大小写会让它们集体对不上，
     * 而那表现为"所有历史 Skill 都被判成篡改"。</p>
     *
     * @param text 待求哈希的文本（调用方已保证非 null，见 {@link #verify}）
     * @return 小写 hex 的 SHA-256；算法不可用时返回空串（与搬迁前的行为一致）
     */
    public static String sha256(String text) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 校验某版本的正文与上传时记录的基线是否一致。
     *
     * <p>此重载没有 Skill 名称可写（异常文案会降级为「该 Skill」），用于只有版本行的场景
     * （如内置种子版本巡检）。执行链路请用 {@link #verify(SkillVersion, String)}，
     * 让 422 文案能指出改的是哪一条配置。</p>
     *
     * @param version 待校验版本
     * @throws SkillIntegrityException 正文与基线不一致（422）
     */
    public static void verify(SkillVersion version) {
        verify(version, null);
    }

    /**
     * 校验某版本的正文与上传时记录的基线是否一致，不一致直接拒绝执行。
     *
     * @param version   待校验版本
     * @param skillName Skill 名称（仅用于 422 文案；可空）
     * @throws SkillIntegrityException 正文与基线不一致（422）
     */
    public static void verify(SkillVersion version, String skillName) {
        if (version == null) {
            // 走到这里说明调用方在取版本之前就校验了——那不是"内容有问题"，是装配顺序写错了
            throw new IllegalArgumentException("待校验的 Skill 版本为 null：必须在取到版本之后校验");
        }
        String recorded = version.getTemplateSha256();
        if (recorded == null || recorded.isBlank()) {
            // V48 之前的历史版本：没有采集过基线。NULL 的事实是"不知道"，不是"被改过"，
            // 把它判成篡改等于让存量版本在升级瞬间集体不可用。
            return;
        }
        String content = version.getPromptTemplate();
        if (content == null || content.isBlank()) {
            // 空模板不在这里抢答：上层 PromptAssembler#resolveVersion 已经用
            // 「prompt 模板为空，请重新上传」报过（那是可操作的提示），这里再抛一句只会盖掉它。
            return;
        }
        String actual = sha256(content);
        if (actual.isEmpty()) {
            // 算法不可用 ≠ 内容被改。宁可报一个明确的内部错误，也不要变成一次假的"篡改"拒绝。
            throw new IllegalStateException("SHA-256 不可用，无法校验 Skill 模板完整性");
        }
        // 大小写不敏感：本系统写入的一律是小写 hex，此处包容手工改库时贴了全大写的场景
        if (!actual.equalsIgnoreCase(recorded.trim())) {
            throw new SkillIntegrityException(skillName, version.getVersion());
        }
    }
}
