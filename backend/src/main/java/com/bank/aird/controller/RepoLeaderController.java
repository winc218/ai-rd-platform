package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.identity.RepoLeaderAssignRequest;
import com.bank.aird.dto.identity.RepoLeaderVO;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.identity.RepoLeaderService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.List;

/**
 * 仓库级牵头人控制器（对齐 07 §21.2 接口 49~51）。
 *
 * <p>权限点 {@code repo:manage}；人工指定（{@code manualOverride=true}）与移除（回退自动解析）。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class RepoLeaderController extends BaseController {

    private final RepoLeaderService repoLeaderService;
    private final UserRepository userRepository;

    public RepoLeaderController(RepoLeaderService repoLeaderService, UserRepository userRepository) {
        this.repoLeaderService = repoLeaderService;
        this.userRepository = userRepository;
    }

    /** 49. 该仓库牵头人列表（含解析来源 STORY/REPO/REQ + 是否人工指定）。 */
    @GetMapping("/repos/{id}/leaders")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<List<RepoLeaderVO>> list(@PathVariable Long id) {
        List<RepoLeaderVO> vos = new ArrayList<>();
        for (RepoLeader leader : repoLeaderService.list(id)) {
            String leaderName = userRepository.findById(leader.getLeaderId())
                    .map(com.bank.aird.entity.User::getName).orElse(null);
            vos.add(RepoLeaderVO.of(leader, leaderName));
        }
        return ApiResponse.ok(vos);
    }

    /** 50. 人工指定仓库级牵头人（manualOverride=true）。 */
    @PostMapping("/repos/{id}/leaders")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoLeaderVO> assign(@PathVariable Long id,
                                            @RequestBody RepoLeaderAssignRequest request) {
        RepoLeader leader = repoLeaderService.assign(id, request.leaderId(), request.requirementId(),
                request.userStoryId(), currentUserId());
        String leaderName = userRepository.findById(leader.getLeaderId())
                .map(com.bank.aird.entity.User::getName).orElse(null);
        return ApiResponse.ok(RepoLeaderVO.of(leader, leaderName));
    }

    /** 51. 移除人工指定（回退自动解析）。 */
    @DeleteMapping("/repos/{id}/leaders/{leaderRowId}")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<Void> remove(@PathVariable Long id, @PathVariable Long leaderRowId) {
        repoLeaderService.remove(id, leaderRowId);
        return ApiResponse.ok();
    }
}
