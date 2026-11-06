package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoModuleRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoModule;
import com.bank.aird.enums.RepoType;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仓库模块清单：增删改 / 唯一(repoId,modulePath) / 从索引导入（无数据时安全返回）。
 */
@SpringBootTest
@Transactional
class RepoModuleServiceTest {

    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoModuleService repoModuleService;

    private Repo newRepo(String key) {
        return repoService.create(new RepoCreateRequest("订单服务后端", key,
                "http://gitlab.intra/order/" + key + ".git", null, "main",
                "订单支付服务", "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }

    @Test
    void crudAndUniqueConstraint() {
        Repo repo = newRepo("mod-key");
        RepoModule m = repoModuleService.create(repo.getId(),
                new RepoModuleRequest("com.bank.order.pay", "支付模块", "订单支付处理",
                        "[{\"className\":\"PayService\"}]", "com.bank.order", 1));
        assertEquals("支付模块", m.getModuleName());

        // 重复 modulePath → 409
        assertThrows(BusinessException.class, () -> repoModuleService.create(repo.getId(),
                new RepoModuleRequest("com.bank.order.pay", "重复", null, null, null, 2)));

        RepoModule updated = repoModuleService.update(repo.getId(), m.getId(),
                new RepoModuleRequest(null, "支付模块V2", "订单支付+退款", null, null, null));
        assertEquals("支付模块V2", updated.getModuleName());
        assertEquals("订单支付+退款", updated.getResponsibility());

        // 全量索引无数据（T03 提供数据源）→ 导入安全返回空，不报错
        List<RepoModule> imported = repoModuleService.importFromIndex(repo.getId());
        assertTrue(imported.isEmpty());
        assertEquals(1, repoModuleService.list(repo.getId()).size());

        repoModuleService.delete(repo.getId(), m.getId());
        assertTrue(repoModuleService.list(repo.getId()).isEmpty());
    }

    @Test
    void moduleMustBelongToRepo() {
        Repo repoA = newRepo("mod-a");
        Repo repoB = newRepo("mod-b");
        RepoModule m = repoModuleService.create(repoA.getId(),
                new RepoModuleRequest("a/b", "模块B", "职责", null, null, 0));
        assertThrows(BusinessException.class,
                () -> repoModuleService.update(repoB.getId(), m.getId(),
                        new RepoModuleRequest(null, "非法", null, null, null, null)));
    }
}
