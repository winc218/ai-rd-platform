package com.bank.aird.service.repo;

import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.entity.Repo;
import com.bank.aird.entity.RepoMemoryChangeLog;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.RepoMemoryIndex;
import com.bank.aird.enums.ChangeSource;
import com.bank.aird.enums.IndexStatus;
import com.bank.aird.enums.RepoType;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 仓库记忆三层：全量索引（INDEXED + 片段落库）/ 增量更新（只处理变化文件 + 去重）/ 状态流转 / 变更记录分页。
 */
@SpringBootTest
@Transactional
class RepoIndexServiceTest {

    @Autowired
    private RepoIndexService indexService;
    @Autowired
    private RepoService repoService;
    @Autowired
    private RepoMemoryChunkRepository chunkRepository;
    @Autowired
    private IdGenerator idGenerator;

    private Repo createRepo(String key) {
        return repoService.create(new RepoCreateRequest("仓库" + key, key,
                "http://gitlab.intra/x/" + key + ".git", null, "main", "职责" + key,
                "Java17/SpringBoot3", RepoType.BACKEND, "TOKEN", null, null));
    }

    @Test
    void fullIndexBuildsRepoMap() {
        Repo repo = createRepo("idx-full");
        RepoMemoryIndex index = indexService.fullIndex(repo.getId());
        assertEquals(IndexStatus.INDEXED, index.getStatus());
        assertTrue(index.getFileCount() > 0, "应解析出源码文件");
        assertTrue(index.getModuleCount() > 0, "应生成模块清单");
        assertNotNull(index.getIndexObjectKey(), "大文件快照应存 OBS 对象键");
        assertFalse(indexService.chunks(repo.getId()).isEmpty(), "代码片段应落库");
        // 幂等：重复全量不产生重复片段
        indexService.fullIndex(repo.getId());
        long after = indexService.chunks(repo.getId()).size();
        assertEquals(index.getFileCount().intValue(), after, "重复全量索引不应产生重复片段");
    }

    @Test
    void incrementalOnlyHandlesChangedFilesAndDedups() {
        Repo repo = createRepo("idx-inc");
        indexService.fullIndex(repo.getId());

        // 制造一个"新增"文件：删除 README 片段后按 ADDED 处理
        RepoMemoryChunk readme = indexService.chunks(repo.getId()).stream()
                .filter(c -> "README.md".equals(c.getFilePath())).findFirst().orElseThrow();
        chunkRepository.delete(readme);

        RepoMemoryChangeLog log1 = indexService.incrementalIndex(repo.getId(), "c1", "c2",
                List.of(new RepoIndexService.ChangedFile("README.md", RepoIndexService.ADDED)),
                ChangeSource.MANUAL);
        assertEquals(1, log1.getAddedCount(), "应处理 1 个新增文件");
        assertEquals(IndexStatus.INCREMENTAL, log1.getStatus());

        // 去重：同内容再次处理 → 跳过（不重复嵌入）
        RepoMemoryChangeLog log2 = indexService.incrementalIndex(repo.getId(), "c2", "c3",
                List.of(new RepoIndexService.ChangedFile("README.md", RepoIndexService.ADDED)),
                ChangeSource.MANUAL);
        assertEquals(0, log2.getAddedCount(), "内容未变应去重");
        assertEquals(0, log2.getModifiedCount());

        // 状态流转：索引状态更新为 INCREMENTAL
        assertEquals(IndexStatus.INCREMENTAL, indexService.indexStatus(repo.getId()).getStatus());

        // 删除文件
        RepoMemoryChangeLog log3 = indexService.incrementalIndex(repo.getId(), "c3", "c4",
                List.of(new RepoIndexService.ChangedFile("README.md", RepoIndexService.DELETED)),
                ChangeSource.MANUAL);
        assertEquals(1, log3.getDeletedCount(), "应处理 1 个删除文件");

        assertEquals(3, indexService.changeLogCount(repo.getId()));
        assertEquals(2, indexService.changeLogs(repo.getId(), 0, 2).size(), "分页应生效");
    }

    @Test
    void statusOfUnindexedRepoIsNotIndexed() {
        Repo repo = createRepo("idx-none");
        RepoMemoryIndex status = indexService.indexStatus(repo.getId());
        assertEquals(IndexStatus.NOT_INDEXED, status.getStatus());
        assertTrue(indexService.chunks(repo.getId()).isEmpty());
    }

    @Test
    void chunkIdAndIndexIdWired() {
        Repo repo = createRepo("idx-wire");
        RepoMemoryIndex index = indexService.fullIndex(repo.getId());
        for (RepoMemoryChunk c : indexService.chunks(repo.getId())) {
            assertEquals(repo.getId(), c.getRepoId());
            assertEquals(index.getId(), c.getIndexId(), "片段应挂到当前索引");
            assertNotNull(c.getContentHash());
            assertNotNull(c.getKeywords());
            assertNotNull(c.getSummary());
        }
    }
}
