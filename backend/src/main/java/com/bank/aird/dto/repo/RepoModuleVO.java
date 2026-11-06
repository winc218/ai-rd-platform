package com.bank.aird.dto.repo;

import com.bank.aird.entity.RepoModule;

/**
 * 仓库模块视图对象。
 */
public record RepoModuleVO(
        Long id,
        Long repoId,
        String modulePath,
        String moduleName,
        String responsibility,
        String keyClassesJson,
        String packagePrefix,
        Integer sort) {

    public static RepoModuleVO of(RepoModule m) {
        return new RepoModuleVO(m.getId(), m.getRepoId(), m.getModulePath(), m.getModuleName(),
                m.getResponsibility(), m.getKeyClassesJson(), m.getPackagePrefix(), m.getSort());
    }
}
