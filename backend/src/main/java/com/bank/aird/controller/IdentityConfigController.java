package com.bank.aird.controller;

import com.bank.aird.common.ApiResponse;
import com.bank.aird.dto.identity.IdentityConfigUpdateRequest;
import com.bank.aird.dto.identity.IdentityConfigVO;
import com.bank.aird.entity.User;
import com.bank.aird.service.identity.IdentityConfigService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Git 邮箱后缀白名单的运行时配置接口（对齐 PRD §4L.3 V2）。
 *
 * <p><b>为什么需要这个接口</b>：{@code app.git-identity.allowed-domains} 只能靠环境变量 /
 * {@code application.yml}，改一次要改部署脚本 + 重启。后缀属于<b>运营数据</b>（并入一个事业部就多一个
 * 后缀），不该让运维去动启动参数。所以白名单落库（{@code identity_config} 单行表，V35），
 * 本接口负责读写，保存后<b>立即生效</b>（服务层直接改内存里的配置对象，校验器读的也是它）。</p>
 *
 * <p><b>开关不在这里</b>：{@code enforceDomain} 是 {@code app.git-identity.enforce-domain} 的
 * <b>生效值</b>，只读返回、不接受写入。它是部署决策（默认关闭）；给一个「点了存不住」的开关，
 * 比不给更糟——那正是本仓反复出现的「看起来配置好了、其实没存」。</p>
 *
 * <p><b>来源必须看得见</b>：响应里的 {@code allowedDomainsSource} 区分 {@code DB}（库里的运营配置）
 * 与 {@code YML_DEFAULT}（yml 默认值 / 库里的行读不出来）。两者不一致时，如果界面上看不出来，
 * 排障的人一定会去查「为什么我改的不生效」或「为什么重启后变了」。</p>
 *
 * <p><b>权限</b>：{@code system:config}（与代码生成配置一致，RBAC 中仅 PLATFORM_ADMIN 拥有）。
 * 保存动作会写审计（{@code IDENTITY_CONFIG_UPDATE}，含前后值），审计在服务层内完成，
 * 避免「控制器改了库却没留痕」。</p>
 */
@RestController
@RequestMapping("/api/v1")
public class IdentityConfigController extends BaseController {

    private final IdentityConfigService identityConfigService;

    public IdentityConfigController(IdentityConfigService identityConfigService) {
        this.identityConfigService = identityConfigService;
    }

    /**
     * 读取当前生效的邮箱后缀白名单（含开关生效值与来源）。
     *
     * @return 生效配置视图
     */
    @GetMapping("/system/identity-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<IdentityConfigVO> getIdentityConfig() {
        return ApiResponse.ok(identityConfigService.get());
    }

    /**
     * 保存邮箱后缀白名单（立即生效 + 落库）。
     *
     * <p>非法条目（空串、含空格、多余 {@code @}、非法字符）整单 400，并在消息里指出<b>第几项</b>
     * ——不静默丢弃：静默丢弃会让人以为存了 3 条、实际只有 2 条。</p>
     *
     * @param request 后缀列表（可空数组：表示开关开启时不允许任何域）
     * @return 保存后的生效配置（来源变为 {@code DB}）
     */
    @PutMapping("/system/identity-config")
    @PreAuthorize("hasAuthority('system:config')")
    public ApiResponse<IdentityConfigVO> updateIdentityConfig(
            @RequestBody IdentityConfigUpdateRequest request) {
        User user = currentUser();
        return ApiResponse.ok(identityConfigService.update(request, user.getId(), user.getName()));
    }
}
