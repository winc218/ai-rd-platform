package com.bank.aird.dto.repo;

import java.util.List;

/**
 * 手动增量更新请求（对齐 07 §9.3 接口 19）。
 *
 * <p>changedFiles 可空：为空时由服务端按当前源码树与已索引片段 diff 推导变化文件。</p>
 */
public record IncrementalIndexRequest(String fromCommit, String toCommit,
                                      List<ChangedFileRequest> changedFiles) {

    /** 变化文件（changeType：ADDED/MODIFIED/DELETED）。 */
    public record ChangedFileRequest(String filePath, String changeType) {
    }
}
