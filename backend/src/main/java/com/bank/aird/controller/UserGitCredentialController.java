package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.common.BusinessException;
import com.bank.aird.dto.credential.GitCredentialBindRequest;
import com.bank.aird.dto.credential.GitCredentialVO;
import com.bank.aird.entity.UserGitCredential;
import com.bank.aird.enums.GitCredentialType;
import com.bank.aird.service.identity.CredentialCryptoService;
import com.bank.aird.service.identity.GitCredentialService;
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
import java.util.Locale;

/**
 * 个人 Git 凭据控制器（路径A，对齐 07 §21.6 接口 65~68）。
 *
 * <p>权限点 {@code user:git-credential}；<b>任何接口不返回凭据明文</b>（仅返回 {@code secretFingerprint} 等脱敏字段）。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class UserGitCredentialController extends BaseController {

    private final GitCredentialService gitCredentialService;
    private final CredentialCryptoService cryptoService;

    public UserGitCredentialController(GitCredentialService gitCredentialService,
                                       CredentialCryptoService cryptoService) {
        this.gitCredentialService = gitCredentialService;
        this.cryptoService = cryptoService;
    }

    /** 65. 我的凭据列表（脱敏）。 */
    @GetMapping("/users/me/git-credentials")
    @PreAuthorize("hasAuthority('user:git-credential')")
    public ApiResponse<List<GitCredentialVO>> listMine() {
        List<GitCredentialVO> vos = new ArrayList<>();
        for (UserGitCredential c : gitCredentialService.listByUser(currentUserId())) {
            vos.add(GitCredentialVO.of(c, cryptoService));
        }
        return ApiResponse.ok(vos);
    }

    /** 66. 自助绑定个人 PAT/OAuth（立即加密；返回脱敏视图）。 */
    @PostMapping("/users/me/git-credentials")
    @PreAuthorize("hasAuthority('user:git-credential')")
    public ApiResponse<GitCredentialVO> bind(@RequestBody GitCredentialBindRequest request) {
        if (request == null) {
            throw new BusinessException(400, "请求体不能为空");
        }
        UserGitCredential bound = gitCredentialService.bind(currentUserId(), request.repoId(),
                parseType(request.credentialType()), request.secret(), request.scope(), request.expiresAt());
        return ApiResponse.ok(GitCredentialVO.of(bound, cryptoService));
    }

    /** 67. 校验凭据有效性（调 GitLab /user；更新 status/lastVerifiedAt）。 */
    @PostMapping("/users/me/git-credentials/{id}/verify")
    @PreAuthorize("hasAuthority('user:git-credential')")
    public ApiResponse<GitCredentialVO> verify(@PathVariable Long id) {
        UserGitCredential verified = gitCredentialService.verify(currentUserId(), id);
        return ApiResponse.ok(GitCredentialVO.of(verified, cryptoService));
    }

    /** 68. 解绑/撤销（置 REVOKED + revokedAt；写审计）。 */
    @DeleteMapping("/users/me/git-credentials/{id}")
    @PreAuthorize("hasAuthority('user:git-credential')")
    public ApiResponse<Void> revoke(@PathVariable Long id) {
        gitCredentialService.revoke(currentUserId(), id);
        return ApiResponse.ok();
    }

    private GitCredentialType parseType(String raw) {
        if (raw == null || raw.isBlank()) {
            return GitCredentialType.PAT;
        }
        try {
            return GitCredentialType.valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new BusinessException(400, "非法凭据类型: " + raw + "（合法值：PAT / OAUTH）");
        }
    }
}
