package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.identity.RepoLeaderAssignRequest;
import com.bank.aird.dto.identity.RepoLeaderVO;
import com.bank.aird.entity.RepoLeader;
import com.bank.aird.entity.User;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.service.identity.LeaderGitIdentityResolver;
import com.bank.aird.service.identity.RepoLeaderService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 仓库级牵头人控制器（对齐 07 §21.2 接口 49~51）。
 *
 * <p>权限点 {@code repo:manage}；人工指定（{@code manualOverride=true}）与移除（回退自动解析）。</p>
 *
 * <p><b>职责边界</b>：本控制器只做「取数 + 组装」，<b>不做任何判定</b>。
 * 牵头人的 Git 身份状态由 {@link LeaderGitIdentityResolver} 判定、文案由
 * {@code LeaderGitState} 提供，前端只负责配色——这是「结论不许凭空产生」的落点。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class RepoLeaderController extends BaseController {

    private final RepoLeaderService repoLeaderService;
    private final UserRepository userRepository;
    private final LeaderGitIdentityResolver leaderGitIdentityResolver;

    public RepoLeaderController(RepoLeaderService repoLeaderService,
                                UserRepository userRepository,
                                LeaderGitIdentityResolver leaderGitIdentityResolver) {
        this.repoLeaderService = repoLeaderService;
        this.userRepository = userRepository;
        this.leaderGitIdentityResolver = leaderGitIdentityResolver;
    }

    /** 49. 该仓库牵头人列表（含解析来源 STORY/REPO/REQ + 是否人工指定 + Git 身份维护状态）。 */
    @GetMapping("/repos/{id}/leaders")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<List<RepoLeaderVO>> list(@PathVariable Long id) {
        List<RepoLeader> leaders = repoLeaderService.list(id);
        // 批量取用户：原来在循环里逐个 findById，行数一多就是 N+1 次查询。
        Map<Long, User> users = usersOf(leaders);
        List<RepoLeaderVO> vos = leaders.stream()
                .map(leader -> toVO(leader, users.get(leader.getLeaderId())))
                .toList();
        return ApiResponse.ok(vos);
    }

    /** 50. 人工指定仓库级牵头人（manualOverride=true）。 */
    @PostMapping("/repos/{id}/leaders")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<RepoLeaderVO> assign(@PathVariable Long id,
                                            @RequestBody RepoLeaderAssignRequest request) {
        RepoLeader leader = repoLeaderService.assign(id, request.leaderId(), request.requirementId(),
                request.userStoryId(), currentUserId());
        // 同样走批量口径（此处只有一行），避免两处各写一套取数逻辑而漏掉 git 状态。
        Map<Long, User> users = usersOf(List.of(leader));
        return ApiResponse.ok(toVO(leader, users.get(leader.getLeaderId())));
    }

    /** 51. 移除人工指定（回退自动解析）。 */
    @DeleteMapping("/repos/{id}/leaders/{leaderRowId}")
    @PreAuthorize("hasAuthority('repo:manage')")
    public ApiResponse<Void> remove(@PathVariable Long id, @PathVariable Long leaderRowId) {
        repoLeaderService.remove(id, leaderRowId);
        return ApiResponse.ok();
    }

    /**
     * 批量取牵头人用户（一次 {@code findAllById}，避免 N+1）。
     *
     * @param leaders 牵头人记录
     * @return {@code userId → User}（用户已删除的不在 map 里）
     */
    private Map<Long, User> usersOf(List<RepoLeader> leaders) {
        List<Long> ids = leaders.stream()
                .map(RepoLeader::getLeaderId)
                .filter(Objects::nonNull)
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        Map<Long, User> map = new HashMap<>();
        for (User u : userRepository.findAllById(ids)) {
            map.put(u.getId(), u);
        }
        return map;
    }

    /**
     * 组装视图（姓名 + Git 身份状态）。
     *
     * @param leader 牵头人记录
     * @param user   牵头人用户（可空）
     * @return 视图对象
     */
    private RepoLeaderVO toVO(RepoLeader leader, User user) {
        String leaderName = user == null ? null : user.getName();
        return RepoLeaderVO.of(leader, leaderName, leaderGitIdentityResolver.resolve(user));
    }
}
