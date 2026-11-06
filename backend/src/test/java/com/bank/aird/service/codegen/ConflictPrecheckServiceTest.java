package com.bank.aird.service.codegen;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoChangeDependency;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.Requirement;
import com.bank.aird.enums.DependencyType;
import com.bank.aird.enums.RepoType;
import com.bank.aird.enums.RequirementStatus;
import com.bank.aird.repository.RepoChangeDependencyRepository;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import com.bank.aird.repository.RequirementRepository;
import com.bank.aird.service.repo.RepoService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 冲突预检：同文件冲突 / 同名类冲突 / 接口契约冲突 三类检测 + 结果可序列化写入 MR 描述。
 */
@SpringBootTest
@Transactional
class ConflictPrecheckServiceTest {

    @Autowired
    private ConflictPrecheckService service;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoMemoryChunkRepository chunkRepository;
    @Autowired
    private RepoChangeDependencyRepository dependencyRepository;
    @Autowired
    private RequirementRepository requirementRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Repo repo(String key) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17", RepoType.BACKEND, "TOKEN", null, null));
    }

    private Requirement requirement() {
        Requirement r = new Requirement();
        r.setId(idGenerator.nextId());
        r.setCode("REQ-CP-" + r.getId());
        r.setTitle("冲突预检需求");
        r.setStatus(RequirementStatus.FEATURE_STORY_CONFIRMED);
        r.setCreatedAt(Instant.now());
        r.setUpdatedAt(Instant.now());
        return requirementRepository.save(r);
    }

    private void seedChunk(Repo repo, String modulePath, String filePath, String symbol) {
        RepoMemoryChunk c = new RepoMemoryChunk();
        c.setId(idGenerator.nextId());
        c.setIndexId(idGenerator.nextId());
        c.setRepoId(repo.getId());
        c.setModulePath(modulePath);
        c.setFilePath(filePath);
        c.setChunkType("CLASS");
        c.setSymbolName(symbol);
        c.setSummary("已有类 " + symbol);
        c.setKeywords(symbol.toLowerCase());
        c.setContentHash("h-" + symbol);
        c.setUpdatedAt(Instant.now());
        chunkRepository.save(c);
    }

    @Test
    void detectsAllThreeConflictTypes() {
        Repo repo = repo("cp");
        Requirement req = requirement();
        seedChunk(repo, "com.bank.order.pay",
                "src/main/java/com/bank/order/pay/PayService.java", "PayService");

        RepoChangeDependency dep = new RepoChangeDependency();
        dep.setId(idGenerator.nextId());
        dep.setRequirementId(req.getId());
        dep.setFromRepoId(repo.getId());
        dep.setToRepoId(repo.getId());
        dep.setType(DependencyType.API_CONTRACT);
        dep.setDescription("后端接口新增字段 → 前端需同步");
        dep.setContractRef("/api/v1/order/pay");
        dep.setCreatedAt(Instant.now());
        dep.setUpdatedAt(Instant.now());
        dependencyRepository.save(dep);

        List<ConflictPrecheckService.GenFile> files = List.of(
                new ConflictPrecheckService.GenFile(
                        "src/main/java/com/bank/order/pay/PayService.java", "PayService", true));

        ConflictPrecheckService.ConflictReport report = service.precheck(repo.getId(), req.getId(), files);

        assertTrue(report.hasConflict());
        assertEquals(1, report.sameFileConflicts().size(), "同文件冲突");
        assertEquals(1, report.sameClassConflicts().size(), "同名类冲突");
        assertEquals(1, report.apiContractConflicts().size(), "接口契约冲突");
        assertTrue(report.toJson().contains("sameFile"));
        assertTrue(report.toJson().contains("hasConflict"));
    }

    @Test
    void noConflictForFreshFiles() {
        Repo repo = repo("cp-clean");
        Requirement req = requirement();
        List<ConflictPrecheckService.GenFile> files = List.of(
                new ConflictPrecheckService.GenFile("src/main/java/com/bank/gen/NewService.java",
                        "NewService", false));
        ConflictPrecheckService.ConflictReport report = service.precheck(repo.getId(), req.getId(), files);
        assertFalse(report.hasConflict());
        assertEquals(0, report.total());
    }
}
