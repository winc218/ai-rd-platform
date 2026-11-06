package com.bank.aird.controller;

import com.bank.aird.common.BusinessException;
import com.bank.aird.entity.User;
import com.bank.aird.repository.UserRepository;
import com.bank.aird.security.SecurityUtils;
import com.bank.aird.security.UserPrincipal;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * 控制器基类：当前登录用户解析。
 */
public abstract class BaseController {

    @Autowired
    private UserRepository userRepository;

    /** 当前登录用户实体。 */
    protected User currentUser() {
        UserPrincipal principal = SecurityUtils.currentUser();
        if (principal == null || principal.id() == null) {
            throw new BusinessException(401, "未登录或登录已过期");
        }
        return userRepository.findById(principal.id())
                .orElseThrow(() -> new BusinessException(401, "用户不存在或已被删除"));
    }

    protected Long currentUserId() {
        return currentUser().getId();
    }
}
