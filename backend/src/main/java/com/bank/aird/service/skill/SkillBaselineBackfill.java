package com.bank.aird.service.skill;

import com.bank.aird.entity.SkillVersion;
import com.bank.aird.repository.SkillVersionRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;

/**
 * <b>为「没有采集过基线」的历史 Skill 版本补一次正文指纹</b>（V48 / P0-2 / A4 的升级回填）。
 *
 * <h3>为什么必须有它（真机验证抓到的缺陷，不是预防性设计）</h3>
 * <p>实测：用全新数据目录启动后，内置 Skill 的 {@code templateSha256} 全是 {@code null}，
 * 于是 {@link SkillContentHash#verify} 按「未记录基线」放行——<b>A4 在真实部署里等于没上线</b>，
 * 而所有单测都是绿的。根因是两条真实路径的叠加：</p>
 * <ol>
 *   <li>{@code DataSourcePathBootstrap#migrateIfMissing} 在数据目录没有库时，会把仓库自带的
 *       {@code data/aird.mv.db}（早期演示库）复制过去。那个库里的 {@code skill_version} 行早于
 *       V48，{@code template_sha256} 全为 NULL；</li>
 *   <li>{@code DataInitializer} 在 {@code userRepository.count() > 0} 时直接 return（存量库分支），
 *       所以「给内置种子写基线」这段逻辑<b>对存量库永远不执行</b>。</li>
 * </ol>
 * <p>单测之所以抓不到：每个用例都是「新上传」或「新种子」，判据覆盖的是自己造的数据，
 * 不是客户现场那份数据。</p>
 *
 * <h3>为什么允许在升级时对当前内容签名</h3>
 * <p>这些行在 V48 之前<b>从未采集过</b>基线，{@code NULL} 的语义是「不知道」，不是「没问题」。
 * 不给它们签，这批版本就<b>永远</b>不受这项校验保护（执行链路读的正是这些行）；签了，
 * 从此以后它们被改就能被发现。签名只发生一次，并且在日志里留下条数，事后可审计。
 * 这与「把未知当成被篡改」（那会让存量版本在升级瞬间集体不可用）是相反方向的取舍：
 * 前者扩大覆盖面，后者制造停线事故。</p>
 *
 * <h3>幂等，且<b>只碰 NULL/空</b>（安全边界，改动前务必读完这段）</h3>
 * <p>本类<b>只处理 {@code template_sha256} 为 null 或空串的行</b>，已有基线的一律不动。
 * 这不是「顺手也重算一下更保险」，而是<b>硬边界</b>：如果无条件重算，
 * 一次绕过界面的篡改会在下次重启时被「自动签名」成合法内容——
 * 那等于把校验做成了自动洗白，A4 就有了一个「重启即恢复」的后门。
 * 用测试钉死这条边界：{@code SkillContentIntegrityTest} 的 I9。</p>
 *
 * <h3>为什么跳过正文为空的行</h3>
 * <p>空正文的行签不出有意义的基线：{@link SkillContentHash#sha256(String)} 对空串也有值，
 * 但那条行本身就是坏的（装配层已经用「prompt 模板为空，请重新上传」报过，那是可操作的提示）。
 * 在这里给它签一个哈希，只会让一个坏行看起来「已校验」。</p>
 *
 * <h3>为什么是 {@link ApplicationRunner} 且 {@code @Order} 靠后</h3>
 * <p>必须晚于 {@code DataInitializer}：那个 Runner 在空库上会播种出新的版本行
 * （它自己写基线，但顺序不能赌）。因为它没有显式 {@code @Order}（默认
 * {@link Ordered#LOWEST_PRECEDENCE}），本类无法靠「更大」排在它之后
 * （{@code Integer.MAX_VALUE} 已是上界），所以给 {@code DataInitializer} 补了
 * {@code LOWEST_PRECEDENCE - 100}，本类用 {@code LOWEST_PRECEDENCE}——
 * 顺序由数值确定，不依赖 Bean 的注册顺序。</p>
 *
 * <p><b>注意</b>：本项目里「数值小 = 先执行」（{@code GenerationTaskRecovery} 是 {@code @Order(20)}），
 * 所以千万不能把本类写成 {@code LOWEST_PRECEDENCE - 100}——那会跑到 {@code DataInitializer}
 * <b>前面</b>去，空库场景下扫到 0 行。</p>
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class SkillBaselineBackfill implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(SkillBaselineBackfill.class);

    private final SkillVersionRepository skillVersionRepository;

    /**
     * @param skillVersionRepository Skill 版本仓储（回填只碰它，不碰 Skill 主表）
     */
    public SkillBaselineBackfill(SkillVersionRepository skillVersionRepository) {
        this.skillVersionRepository = skillVersionRepository;
    }

    /**
     * 启动时执行一次（Spring 调这个入口；逻辑在 {@link #backfill()} 里，便于单测直接调）。
     *
     * <p><b>不加 {@code @Transactional}</b>：本方法本身不碰库，事务边界在 {@link #backfill()} 上。
     * 自调用会绕过代理，所以如果把事务声明在这里是拿不到的——与其留一个看起来有事务、
     * 实际没有的注解，不如把边界放在真正做写操作的那个方法上。</p>
     *
     * @param args 启动参数（本类不使用）
     */
    @Override
    public void run(ApplicationArguments args) {
        backfill();
    }

    /**
     * 扫描所有「未采集基线」的版本，就地补上 {@code sha256(promptTemplate)}。
     *
     * <p>幂等：连续调用两次，第二次扫到 0 行、返回 0、不打日志。
     * 只签名一次，所以一次篡改不会被下一次启动「洗白」（见类注释）。</p>
     *
     * @return 本次真正建立基线的条数（{@code 0} 表示无需回填）
     */
    @Transactional
    public int backfill() {
        List<SkillVersion> candidates = skillVersionRepository.findVersionsWithoutTemplateBaseline();
        if (candidates.isEmpty()) {
            return 0;
        }

        List<SkillVersion> signed = new ArrayList<>(candidates.size());
        int blankSkipped = 0;
        for (SkillVersion version : candidates) {
            String content = version.getPromptTemplate();
            if (content == null || content.isBlank()) {
                // 坏行不签名：空正文由装配层报「模板为空，请重新上传」，这里签了只会让坏行看起来已校验
                blankSkipped++;
                continue;
            }
            String hash = SkillContentHash.sha256(content);
            if (hash.isEmpty()) {
                // 算法不可用 ≠ 可以跳过：继续下去会把「没签成」当成「不用签」，静默留下未保护的行
                log.error("SHA-256 不可用，V48 升级回填中止（已处理 {} 条）。请检查 JDK 后重启",
                        signed.size());
                break;
            }
            version.setTemplateSha256(hash);
            signed.add(version);
        }

        if (!signed.isEmpty()) {
            skillVersionRepository.saveAll(signed);
        }

        // N=0 不打 INFO：这个 Runner 每次启动都会跑，正常的库（V48 之后）不该被刷屏
        if (!signed.isEmpty()) {
            log.info("为 {} 条未采集基线的历史 Skill 版本建立基线（V48 升级回填）", signed.size());
        }
        if (blankSkipped > 0) {
            // 只在真有坏行时提示，且不升级成 WARN：这是数据问题，装配层有更具体的文案
            log.info("另有 {} 条历史 Skill 版本正文为空，未建立基线（执行时会报「模板为空」）", blankSkipped);
        }
        return signed.size();
    }
}
