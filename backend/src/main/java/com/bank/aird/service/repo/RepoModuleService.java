package com.bank.aird.service.repo;

import com.bank.aird.common.BusinessException;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.dto.repo.RepoModuleRequest;
import com.bank.aird.dto.repo.RepoModuleVO;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.entity.RepoModule;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import com.bank.aird.repository.RepoModuleRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 仓库模块清单服务（对齐 07 §2.2.2 / PRD §4G.3）。
 *
 * <p>模块职责是 AI 推测命中的关键依据。UNIQUE(repoId, modulePath)。
 * {@code importFromIndex} 从仓库记忆三层（{@link RepoMemoryChunk}）派生模块清单（T03 提供数据源）。</p>
 */
@Service
public class RepoModuleService {

    private static final Logger log = LoggerFactory.getLogger(RepoModuleService.class);

    private final RepoModuleRepository repoModuleRepository;
    private final RepoMemoryChunkRepository repoMemoryChunkRepository;
    private final RepoService repoService;
    private final IdGenerator idGenerator;

    public RepoModuleService(RepoModuleRepository repoModuleRepository,
                             RepoMemoryChunkRepository repoMemoryChunkRepository,
                             RepoService repoService,
                             IdGenerator idGenerator) {
        this.repoModuleRepository = repoModuleRepository;
        this.repoMemoryChunkRepository = repoMemoryChunkRepository;
        this.repoService = repoService;
        this.idGenerator = idGenerator;
    }

    public List<RepoModuleVO> list(Long repoId) {
        repoService.getOrThrow(repoId);
        return repoModuleRepository.findByRepoIdOrderBySortAsc(repoId).stream()
                .map(RepoModuleVO::of).toList();
    }

    @Transactional
    public RepoModule create(Long repoId, RepoModuleRequest req) {
        repoService.getOrThrow(repoId);
        if (req.modulePath() == null || req.modulePath().isBlank()) {
            throw new BusinessException(400, "模块路径 modulePath 不能为空");
        }
        if (repoModuleRepository.existsByRepoIdAndModulePath(repoId, req.modulePath())) {
            throw BusinessException.conflict("该模块路径已存在：" + req.modulePath());
        }
        RepoModule m = new RepoModule();
        m.setId(idGenerator.nextId());
        m.setRepoId(repoId);
        applyRequest(m, req);
        m.setCreatedAt(Instant.now());
        m.setUpdatedAt(Instant.now());
        return repoModuleRepository.save(m);
    }

    @Transactional
    public RepoModule update(Long repoId, Long moduleId, RepoModuleRequest req) {
        RepoModule m = getOrThrow(repoId, moduleId);
        if (req.modulePath() != null && !req.modulePath().isBlank()
                && !req.modulePath().equals(m.getModulePath())) {
            if (repoModuleRepository.existsByRepoIdAndModulePath(repoId, req.modulePath())) {
                throw BusinessException.conflict("该模块路径已存在：" + req.modulePath());
            }
            m.setModulePath(req.modulePath());
        }
        if (req.moduleName() != null) m.setModuleName(req.moduleName());
        if (req.responsibility() != null) m.setResponsibility(req.responsibility());
        if (req.keyClassesJson() != null) m.setKeyClassesJson(req.keyClassesJson());
        if (req.packagePrefix() != null) m.setPackagePrefix(req.packagePrefix());
        if (req.sort() != null) m.setSort(req.sort());
        m.setUpdatedAt(Instant.now());
        return repoModuleRepository.save(m);
    }

    @Transactional
    public void delete(Long repoId, Long moduleId) {
        RepoModule m = getOrThrow(repoId, moduleId);
        repoModuleRepository.delete(m);
    }

    /**
     * 从全量索引自动导入模块清单（人工可再编辑）。
     *
     * <p>数据源为仓库记忆三层（{@link RepoMemoryChunk}，由 T03 的全量索引写入）；
     * 索引尚未建立时为空，返回现有模块清单（不报错）。</p>
     */
    @Transactional
    public List<RepoModule> importFromIndex(Long repoId) {
        repoService.getOrThrow(repoId);
        Set<String> modulePaths = new LinkedHashSet<>();
        for (RepoMemoryChunk chunk : repoMemoryChunkRepository.findByRepoId(repoId)) {
            if (chunk.getModulePath() != null && !chunk.getModulePath().isBlank()) {
                modulePaths.add(chunk.getModulePath());
            }
        }
        List<RepoModule> result = new ArrayList<>();
        int sort = 0;
        for (String modulePath : modulePaths) {
            RepoModule existing = repoModuleRepository.findByRepoIdAndModulePath(repoId, modulePath).orElse(null);
            if (existing != null) {
                result.add(existing);
                sort++;
                continue;
            }
            RepoModule m = new RepoModule();
            m.setId(idGenerator.nextId());
            m.setRepoId(repoId);
            m.setModulePath(modulePath);
            m.setModuleName(lastSegment(modulePath));
            m.setResponsibility("（由全量索引自动导入，待人工补充职责）");
            m.setSort(sort++);
            m.setCreatedAt(Instant.now());
            m.setUpdatedAt(Instant.now());
            result.add(repoModuleRepository.save(m));
        }
        if (result.isEmpty()) {
            log.info("仓库 {} 全量索引暂无数据（T03 提供数据源），模块清单导入为空", repoId);
        }
        return result;
    }

    private RepoModule getOrThrow(Long repoId, Long moduleId) {
        RepoModule m = repoModuleRepository.findById(moduleId)
                .orElseThrow(() -> BusinessException.notFound("仓库模块不存在: " + moduleId));
        if (!repoId.equals(m.getRepoId())) {
            throw BusinessException.notFound("模块不属于该仓库: " + moduleId);
        }
        return m;
    }

    private void applyRequest(RepoModule m, RepoModuleRequest req) {
        m.setModulePath(req.modulePath());
        m.setModuleName(req.moduleName() != null ? req.moduleName() : lastSegment(req.modulePath()));
        m.setResponsibility(req.responsibility());
        m.setKeyClassesJson(req.keyClassesJson());
        m.setPackagePrefix(req.packagePrefix());
        m.setSort(req.sort() == null ? 0 : req.sort());
    }

    /** 取模块路径最后一段作为默认模块名。 */
    private String lastSegment(String path) {
        if (path == null || path.isBlank()) {
            return null;
        }
        String normalized = path.replace('\\', '/');
        int idx = normalized.lastIndexOf('/');
        if (idx < 0) {
            int dot = normalized.lastIndexOf('.');
            return dot < 0 ? normalized : normalized.substring(dot + 1);
        }
        return normalized.substring(idx + 1);
    }
}
