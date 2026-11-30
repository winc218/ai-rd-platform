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
 * <p><b>文案逐字固定</b>（单行，前端走全局 toast，换行会被压成一片），并且<b>只许指向产品里真能走通的路径</b>：
 * 本系统没有版本回滚端点，也没有"新增版本/重新发布/重置基线"这类端点（{@code PUT /skills/{id}}
 * 只改 name/description/owner），{@code SkillService.upload} 对同编码重传一律 409
 * （{@code existsBySkillCode}）。因此产品内唯一真实的恢复路径是一串手动动作 ——
 * <b>把该阶段的默认 Skill 换成另一条 → 删除这一条 → 用同一编码重新上传</b>。</p>
 *
 * <p>文案只点到"重新上传"以及它绕不开的前提"需先解除默认绑定"，不再承诺任何一个一键动作：
 * 少说这半句，管理员直接重传就会撞 409，却不知道原因。写上"请点击回滚"或"重新发布该版本"
 * 等于让用户去点一个根本不存在的按钮 —— 与本类拒绝"回滚"用的是同一条判据
 * （<b>不能指一条走不通的路</b>）。</p>
 *
 * <p><b>要承认这不是完整体验</b>：恢复入口（重新发布 / 重建基线）已作为后续事项单独记录，
 * 不在本次范围内；本次只保证"该拒绝的拒绝清楚，且给出的路径确实能走通"。</p>
 */
public class SkillIntegrityException extends BusinessException {

    /** 业务码（同时是 HTTP 状态，映射见 GlobalExceptionHandler）。 */
    public static final int CODE = 422;

    /**
     * 拒绝文案模板。
     *
     * <p>两个占位依次是 Skill 名称、版本号：同时挂了多个 Skill 时，
     * 只说"模板不一致"没人知道该改哪一个。</p>
     */
    private static final String TEMPLATE =
            "「%s」v%s 的模板内容与上传时记录不一致，已拒绝执行；请联系平台管理员重新上传该 Skill（同编码重传前需先解除默认绑定）";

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
