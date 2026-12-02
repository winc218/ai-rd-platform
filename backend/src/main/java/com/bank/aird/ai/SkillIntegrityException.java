package com.bank.aird.ai;

import com.bank.aird.common.BusinessException;

/**
 * Skill 模板完整性拒绝（P0-2 / A4）。
 *
 * <p><b>为什么是 422 而不是 400/409</b>：调用方没有传错任何东西——请求是合法的，
 * 是<b>服务端里那条配置</b>与它自己的上传记录不一致。归 400 会让用户去查自己的报文，
 * 归 409 会让人以为"重试一次就好"（本系统同编码重传必 409 冲突，重试永远好不了）。
 * 422 = 语义不可处理，正好对应"内容不可信、已拒绝执行"。</p>
 *
 * <p><b>文案逐字固定</b>（单行，前端走全局 toast，换行会被压成一片），并且<b>只许指向产品里真能走通的路径</b>。</p>
 *
 * <p><b>P0-2b（2026-12-02）起，产品内有了真正的恢复入口</b>：
 * {@code POST /api/v1/skills/{id}/versions/{vid}/rebaseline} 可以把当前库里的正文重新签成基线
 * （仅平台管理员，记审计含旧哈希），前端入口在「Skill 管理 → 详情 → 版本列表 → 重建内容基线」。
 * 所以文案的第一条出路是【重建内容基线】，第二条才是重新上传。</p>
 *
 * <p><b>为什么仍保留"重新上传"这条</b>：两者解决的问题不同。重建基线是"我核对过，现在这份就该是基线"；
 * 重新上传是"这份内容我不要了，换一份"。只留前者会让想换内容的人去点一个"承认现状"的按钮——
 * 那是把两种意图混成一个。但重新上传有个绕不开的前提：同编码重传一律 409
 * （{@code existsBySkillCode}），所以必须写明"需先解除默认绑定"，否则管理员会撞 409 而不知道原因。</p>
 *
 * <p><b>不许写的两种话</b>：① "请点击回滚 / 重新发布该版本"——本系统没有版本回滚端点；
 * ② 只写"重新上传"而不提重建基线——那是 P0-2b 之前的老文案，等于让管理员去走一条更远且更难的路
 * （先换默认、再删除、再重传），而一键恢复就在同一屏上。</p>
 */
public class SkillIntegrityException extends BusinessException {

    /** 业务码（同时是 HTTP 状态，映射见 GlobalExceptionHandler）。 */
    public static final int CODE = 422;

    /**
     * 拒绝文案模板。
     *
     * <p>两个占位依次是 Skill 名称、版本号：同时挂了多个 Skill 时，
     * 只说"模板不一致"没人知道该改哪一个。</p>
     *
     * <p><b>为什么这么紧</b>：前端全局 toast 单行展示，超过 80 字会被截断成半句话——
     * 而被截掉的往往正是"需先解除默认绑定"这类前提。所以两条出路都点到，但不展开步骤。</p>
     */
    private static final String TEMPLATE =
            "「%s」v%s 模板内容与上传记录不一致，已拒绝执行；请管理员点【重建内容基线】或重新上传（需先解除默认绑定）";

    /**
     * @param skillName Skill 名称（未知时传 null，文案降级为「该 Skill」）
     * @param version   Skill 版本号
     */
    public SkillIntegrityException(String skillName, String version) {
        super(CODE, String.format(TEMPLATE, displayName(skillName), version));
    }

    /** 名称缺失时的降级：宁可写得笼统，也不要让「null」出现在给用户看的文案里。 */
    private static String displayName(String skillName) {
        return skillName == null || skillName.isBlank() ? "该 Skill" : skillName;
    }
}
