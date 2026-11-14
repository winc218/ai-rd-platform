package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoUpdateRequest;
import com.bank.aird.dto.repo.RepoVO;
import com.bank.aird.entity.Repo;
import com.bank.aird.enums.RepoType;
import com.bank.aird.repository.RepoRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仓库托管平台（{@code provider}）在<b>接口三面</b>上的可达性。
 *
 * <p><b>为什么单独一个测试类</b>：V24 早就加了 {@code repo.provider} 列，路由也确实按它走
 * （{@code GitLabSyncService} 判 GITHUB 就换 {@code GitHubApiClient}，GitLab 的
 * {@code GitLabApiClient} 一次都不碰），但 {@code RepoVO} 里没有这个字段、创建/更新请求也不接受它。
 * 结果是：<b>能力在，但用户够不着</b>——列表接口返回的每条仓库都看不出托管在哪，
 * 也没法通过接口新建一个 GitHub 仓库，只能由测试代码直接改实体。
 * 这类「后端实现了、契约没暴露」的缺口，单测按服务层写是发现不了的，必须从 VO 与 DTO 这一面断言。</p>
 *
 * <p>覆盖四件事：</p>
 * <ol>
 *   <li><b>默认不变</b>：不传 provider 的仓库仍是 GITLAB——存量行为零变化；</li>
 *   <li><b>能建能改</b>：创建和更新都接受 provider，大小写不敏感并归一化成大写；</li>
 *   <li><b>非法值明确拒绝</b>：不是静默回退成 GITLAB（那会让用户以为建的是 GitHub 仓库）；</li>
 *   <li><b>VO 一定带得出</b>：包括 {@code null} 的老数据，也要给出 GITLAB 而不是 null，
 *       否则前端又回到「看不出平台」。</li>
 * </ol>
 */
@SpringBootTest
@Transactional
class RepoProviderContractTest {

    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoRepository repoRepository;

    private RepoCreateRequest createReq(String key, String provider) {
        return new RepoCreateRequest("仓库" + key, key, "https://github.com/winc218/" + key,
                "winc218/" + key, "main", "职责", "Java17/SpringBoot3", RepoType.BACKEND,
                "TOKEN", null, null, provider);
    }

    // ---------- 1. 默认不变 ----------

    @Test
    void createWithoutProviderStillDefaultsToGitLab() {
        Repo repo = repoService.create(createReq("prov-default", null));
        assertEquals("GITLAB", repo.getProvider(),
                "不传 provider 必须仍是 GITLAB，否则上线即改变全部新建仓库的行为");
    }

    // ---------- 2. 能建能改 ----------

    @Test
    void createAcceptsGitHubProvider() {
        Repo repo = repoService.create(createReq("prov-gh", "GITHUB"));
        assertEquals("GITHUB", repo.getProvider());

        Repo loaded = repoService.getOrThrow(repo.getId());
        assertEquals("GITHUB", loaded.getProvider(), "GITHUB 必须真的落库，不能只存在于返回对象");
    }

    @Test
    void createNormalizesProviderCase() {
        Repo repo = repoService.create(createReq("prov-lower", "github"));
        assertEquals("GITHUB", repo.getProvider(),
                "大小写不敏感并归一化：路由侧用的是 equalsIgnoreCase，存小写会让库里的值参差不齐");
    }

    @Test
    void updateSwitchesProvider() {
        Repo repo = repoService.create(createReq("prov-switch", "GITLAB"));
        Repo updated = repoService.update(repo.getId(),
                new RepoUpdateRequest(null, null, null, null, null, null, null, null, null, null, "GITHUB"));
        assertEquals("GITHUB", updated.getProvider());

        Repo loaded = repoService.getOrThrow(repo.getId());
        assertEquals("GITHUB", loaded.getProvider(), "切换平台必须落库，否则路由仍走旧平台");
    }

    @Test
    void updateWithoutProviderLeavesItUnchanged() {
        Repo repo = repoService.create(createReq("prov-keep", "GITHUB"));
        Repo updated = repoService.update(repo.getId(),
                new RepoUpdateRequest("新名字", null, null, null, null, null, null, null, null, null, null));
        assertEquals("新名字", updated.getName());
        assertEquals("GITHUB", updated.getProvider(),
                "provider 为 null 表示「不修改」，不能被当成「重置为默认」");
    }

    // ---------- 3. 非法值明确拒绝 ----------

    @Test
    void createRejectsUnknownProviderInsteadOfSilentlyDefaulting() {
        BusinessException e = assertThrows(BusinessException.class,
                () -> repoService.create(createReq("prov-bad", "GITEE")));

        assertEquals(400, e.getCode());
        assertTrue(e.getMessage().contains("GITEE"), "要指出是哪个值不合法：" + e.getMessage());
        assertTrue(e.getMessage().contains("GITHUB") && e.getMessage().contains("GITLAB"),
                "要告诉调用方合法取值有哪些：" + e.getMessage());
    }

    @Test
    void updateRejectsUnknownProvider() {
        Repo repo = repoService.create(createReq("prov-bad-upd", "GITLAB"));
        BusinessException e = assertThrows(BusinessException.class,
                () -> repoService.update(repo.getId(),
                        new RepoUpdateRequest(null, null, null, null, null, null, null, null, null, null,
                                "BITBUCKET")));
        assertEquals(400, e.getCode());
        assertEquals("GITLAB", repoService.getOrThrow(repo.getId()).getProvider(),
                "被拒绝的更新不得留下半截写入");
    }

    // ---------- 4. VO 一定带得出 ----------

    @Test
    void voExposesProvider() {
        Repo repo = repoService.create(createReq("prov-vo", "GITHUB"));
        RepoVO vo = repoService.toVO(repo);
        assertEquals("GITHUB", vo.provider(), "RepoVO 不带 provider，前端就永远看不出仓库托管在哪");
    }

    @Test
    void listExposesProvider() {
        repoService.create(createReq("prov-list", "GITHUB"));
        RepoVO hit = repoService.list("prov-list", null, null).stream()
                .filter(v -> "prov-list".equals(v.repoKey()))
                .findFirst().orElseThrow();
        assertEquals("GITHUB", hit.provider(), "列表接口同样要带 provider，否则列表页看不出平台");
    }

    @Test
    void voExposesProviderLabel() {
        Repo repo = repoService.create(createReq("prov-label", "GITHUB"));
        RepoVO vo = repoService.toVO(repo);
        // 与 typeLabel/statusLabel 的既有约定一致：code 给机器，label 给人看
        assertNotNull(vo.providerLabel(), "label 为空会让前端只能硬编码平台中文名");
        assertFalse(vo.providerLabel().isBlank());
    }

    @Test
    void voNormalizesNullProviderToGitLab() {
        // 模拟 V24 之前写入、或反序列化拿到的 null provider
        Repo repo = repoService.create(createReq("prov-null-vo", "GITHUB"));
        repo.setProvider(null);
        RepoVO vo = repoService.toVO(repoRepository.save(repo));
        assertEquals("GITLAB", vo.provider(),
                "老数据 provider 可能缺失，VO 必须给默认值而不是 null（与实体默认值一致）");
        assertNotNull(vo.provider());
    }
}
