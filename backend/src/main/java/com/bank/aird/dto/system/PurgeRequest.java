package com.bank.aird.dto.system;

import lombok.Data;

import java.util.List;

/**
 * 数据清除执行请求。
 *
 * <p>字段全部由服务端再次校验：前端校验只是体验优化，不作为安全边界。</p>
 */
@Data
public class PurgeRequest {

    /** 要清除的域编码列表（{@code PurgeDomainEnum.code}），至少一个。 */
    private List<String> domains;

    /** 确认短语，必须逐字等于「清除数据」。 */
    private String confirmPhrase;

    /** 当前登录管理员本人的登录密码（服务端用 BCrypt 校验）。 */
    private String password;

    /**
     * 是否执行前自动备份。
     *
     * <p>默认 {@code true}（最保守）：字段缺省或为 {@code null} 时按「开启备份」处理，
     * 避免调用方漏传参数导致无备份直接删除。</p>
     */
    private Boolean backup = Boolean.TRUE;
}
