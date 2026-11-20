package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.repo.ChangeLogVO;
import com.bank.aird.dto.repo.FullIndexRequest;
import com.bank.aird.dto.repo.IncrementalIndexRequest;
import com.bank.aird.dto.repo.IndexStatusVO;
import com.bank.aird.dto.repo.PageVO;
import com.bank.aird.enums.ChangeSource;
import com.bank.aird.service.repo.RepoIndexService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 仓库记忆（三层）控制器（对齐 07 §9.3 接口 17~20）。
 *
 * <p>「仓库管理」菜单下功能，权限点 {@code repo:manage}。</p>
 */
@RestController
@RequestMapping("/api/v1/repos")
public class RepoIndexController extends BaseController {

    private final RepoIndexService repoIndexService;

    public RepoIndexController(RepoIndexService repoIndexService) {
        this.repoIndexService = repoIndexService;
    }

    /** 17. 触发全量索引（同步返回索引状态）。 */
    @PostMapping("/{id}/index/full")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<IndexStatusVO> fullIndex(@PathVariable Long id,
                                                @RequestBody(required = false) FullIndexRequest request) {
        // 传当前用户：读私有仓库时用他在「我的 Git 凭据」里绑的 PAT（service 不读 SecurityContext）
        return ApiResponse.ok(IndexStatusVO.of(repoIndexService.fullIndex(id, currentUserId())));
    }

    /** 18. 索引状态。 */
    @GetMapping("/{id}/index/status")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<IndexStatusVO> status(@PathVariable Long id) {
        return ApiResponse.ok(IndexStatusVO.of(repoIndexService.indexStatus(id)));
    }

    /** 19. 手动增量更新。 */
    @PostMapping("/{id}/index/incremental")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<ChangeLogVO> incremental(@PathVariable Long id,
                                                @RequestBody IncrementalIndexRequest request) {
        List<RepoIndexService.ChangedFile> changed = request == null || request.changedFiles() == null
                ? List.of()
                : request.changedFiles().stream()
                .map(c -> new RepoIndexService.ChangedFile(c.filePath(), c.changeType()))
                .toList();
        return ApiResponse.ok(ChangeLogVO.of(repoIndexService.incrementalIndex(id,
                request == null ? null : request.fromCommit(),
                request == null ? null : request.toCommit(),
                changed, ChangeSource.MANUAL, currentUserId())));
    }

    /** 20. 增量变更记录（分页）。 */
    @GetMapping("/{id}/index/changes")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<PageVO<ChangeLogVO>> changes(@PathVariable Long id,
                                                    @RequestParam(defaultValue = "0") int page,
                                                    @RequestParam(defaultValue = "20") int size) {
        List<ChangeLogVO> records = repoIndexService.changeLogs(id, page, size).stream()
                .map(ChangeLogVO::of).toList();
        long total = repoIndexService.changeLogCount(id);
        return ApiResponse.ok(PageVO.of(records, total, page, size));
    }
}
