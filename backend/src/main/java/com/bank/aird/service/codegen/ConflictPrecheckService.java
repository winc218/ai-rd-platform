package com.bank.aird.service.codegen;

import com.bank.aird.common.JsonUtil;
import com.bank.aird.entity.CodeGenTask;
import com.bank.aird.entity.RepoChangeDependency;
import com.bank.aird.entity.RepoMemoryChunk;
import com.bank.aird.enums.CodeGenStatus;
import com.bank.aird.enums.DependencyType;
import com.bank.aird.repository.CodeGenTaskRepository;
import com.bank.aird.repository.RepoChangeDependencyRepository;
import com.bank.aird.repository.RepoMemoryChunkRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 冲突预检服务（对齐 07 §7.3）。
 *
 * <p>提交 MR 前做静态分析，三项检测：① 同文件冲突（与在途/已有文件改同一文件）；
 * ② 同名类冲突（新增类名 ↔ 目标模块已有/在途分支新增类名）；③ 接口契约冲突（新增/修改接口签名 ↔
 * 在途分支接口变更，配合 {@code RepoChangeDependency}）。结果写 {@code conflictReportJson} 并注入 MR 描述。</p>
 */
@Service
public class ConflictPrecheckService {

    private static final Logger log = LoggerFactory.getLogger(ConflictPrecheckService.class);

    /** 在途状态（已推分支/已建 MR/评审中）——作为冲突比对范围。 */
    private static final EnumSet<CodeGenStatus> IN_FLIGHT = EnumSet.of(
            CodeGenStatus.PUSHED, CodeGenStatus.MR_CREATED, CodeGenStatus.REVIEWING);

    private final RepoMemoryChunkRepository chunkRepository;
    private final CodeGenTaskRepository codeGenTaskRepository;
    private final RepoChangeDependencyRepository dependencyRepository;

    public ConflictPrecheckService(RepoMemoryChunkRepository chunkRepository,
                                   CodeGenTaskRepository codeGenTaskRepository,
                                   RepoChangeDependencyRepository dependencyRepository) {
        this.chunkRepository = chunkRepository;
        this.codeGenTaskRepository = codeGenTaskRepository;
        this.dependencyRepository = dependencyRepository;
    }

    /** 待预检的生成产物（className 可空；apiChange 标记接口契约变更）。 */
    public record GenFile(String filePath, String className, boolean apiChange) {
    }

    /** 冲突预检结果。 */
    public record ConflictReport(List<Map<String, Object>> sameFileConflicts,
                                 List<Map<String, Object>> sameClassConflicts,
                                 List<Map<String, Object>> apiContractConflicts) {

        public boolean hasConflict() {
            return !sameFileConflicts.isEmpty() || !sameClassConflicts.isEmpty()
                    || !apiContractConflicts.isEmpty();
        }

        public int total() {
            return sameFileConflicts.size() + sameClassConflicts.size() + apiContractConflicts.size();
        }

        public String toJson() {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("sameFile", sameFileConflicts);
            m.put("sameClass", sameClassConflicts);
            m.put("apiContract", apiContractConflicts);
            m.put("total", total());
            m.put("hasConflict", hasConflict());
            return JsonUtil.toJson(m);
        }
    }

    /** 执行三项冲突预检。 */
    public ConflictReport precheck(Long repoId, Long requirementId, List<GenFile> files) {
        List<GenFile> genFiles = files == null ? List.of() : files;
        List<RepoMemoryChunk> existing = repoId == null ? List.of() : chunkRepository.findByRepoId(repoId);
        List<CodeGenTask> inFlight = inFlightTasks(repoId);

        List<Map<String, Object>> sameFile = new ArrayList<>();
        List<Map<String, Object>> sameClass = new ArrayList<>();
        List<Map<String, Object>> apiContract = new ArrayList<>();

        for (GenFile gf : genFiles) {
            // ① 同文件冲突：与仓库已有文件同名
            for (RepoMemoryChunk c : existing) {
                if (c.getFilePath() != null && c.getFilePath().equals(gf.filePath())) {
                    sameFile.add(conflictEntry(gf.filePath(), "existing:" + c.getFilePath(), null,
                            "该文件在目标仓库已存在"));
                }
            }
            // ① 同文件冲突：与同仓库在途分支（已推分支/已建 MR）潜在同文件
            for (CodeGenTask task : inFlight) {
                sameFile.add(conflictEntry(gf.filePath(), "branch:" + nullSafe(task.getBranchName()),
                        task.getMrIid(), "该仓库存在在途代码生成任务（分支 " + nullSafe(task.getBranchName()) + "）"));
            }
            // ② 同名类冲突：与目标模块已有类名一致
            if (gf.className() != null && !gf.className().isBlank()) {
                for (RepoMemoryChunk c : existing) {
                    if (gf.className().equals(c.getSymbolName())) {
                        sameClass.add(conflictEntry(gf.className(), "existing:" + nullSafe(c.getModulePath()),
                                null, "目标模块已存在同名类"));
                    }
                }
            }
            // ③ 接口契约冲突：接口变更 ↔ 在途跨仓库接口依赖
            if (gf.apiChange()) {
                for (RepoChangeDependency dep : dependencies(requirementId, repoId)) {
                    if (dep.getType() == DependencyType.API_CONTRACT) {
                        apiContract.add(conflictEntry(gf.filePath(),
                                nullSafe(dep.getContractRef()), null,
                                "存在跨仓库接口契约依赖：" + nullSafe(dep.getDescription())));
                    }
                }
            }
        }

        ConflictReport report = new ConflictReport(sameFile, sameClass, apiContract);
        if (report.hasConflict()) {
            log.info("冲突预检发现 {} 项冲突（repo={}）", report.total(), repoId);
        }
        return report;
    }

    /** 预检并序列化（写入 MR 描述）。 */
    public String precheckJson(Long repoId, Long requirementId, List<GenFile> files) {
        return precheck(repoId, requirementId, files).toJson();
    }

    // ---------- 内部 ----------

    private List<CodeGenTask> inFlightTasks(Long repoId) {
        List<CodeGenTask> result = new ArrayList<>();
        if (repoId == null) {
            return result;
        }
        for (CodeGenTask t : codeGenTaskRepository.findAll()) {
            if (repoId.equals(t.getRepoId()) && t.getStatus() != null && IN_FLIGHT.contains(t.getStatus())) {
                result.add(t);
            }
        }
        return result;
    }

    private List<RepoChangeDependency> dependencies(Long requirementId, Long repoId) {
        List<RepoChangeDependency> deps = new ArrayList<>();
        if (requirementId != null) {
            for (RepoChangeDependency d : dependencyRepository.findByRequirementId(requirementId)) {
                if (d.getType() == DependencyType.API_CONTRACT) {
                    deps.add(d);
                }
            }
        }
        return deps;
    }

    private Map<String, Object> conflictEntry(String subject, String conflictWith, String otherMr, String reason) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("subject", subject);
        m.put("conflictWith", conflictWith);
        m.put("otherMr", otherMr);
        m.put("reason", reason);
        return m;
    }

    private String nullSafe(String s) {
        return s == null ? "" : s;
    }
}
