package com.bank.aird.dto.codegen;

import java.util.List;

/**
 * 「按文件重做」结果（{@code POST /api/v1/code-gen/tasks/{id}/retry-files} 的响应）。
 *
 * <h3>{@code result} 的三态，及其为什么不能压成"成功/失败"</h3>
 * <ul>
 *   <li>{@link #SUCCESS}：勾选的路径<b>全部</b>回来了（{@code missing} 为空）。</li>
 *   <li>{@link #PARTIAL}：有路径没回来，但<b>已经更新的照常合并、不回滚</b>。
 *       做成"要么全成要么全不动"会让用户白等一轮模型调用——已经改好的那部分没有任何理由丢掉。</li>
 *   <li>{@link #FAILED}：模型侧<b>什么都没给出</b>（返回值为空，不是"少给了几个"），
 *       且一条都没更新。此时库里的产物与调用前<b>逐字节相同</b>，任务状态也逐字不变
 *       （{@code FAILED} 仍是 {@code FAILED}）。</li>
 * </ul>
 * <p><b>"未返回"绝不等于"完成"</b>：模型漏掉一个勾选路径而页面报成功，用户会以为改完了，
 * 导出包里少的那个文件一路没有任何地方会说，直到 {@code git apply} 之后回查才判缺失——
 * 那时人已经把 commit 推上去了。</p>
 * <p><b>"未返回"就是 {@code PARTIAL}，不看有没有别的路径被更新</b>：只勾 1 个、模型偏偏漏了它，
 * 这一格也不许说成"成功"；有部分更新时同样不许回滚。{@code FAILED} 只留给"模型什么都没给"，
 * 那种情况下"少给了几个"这个描述本身就不成立。</p>
 *
 * <h3>为什么 {@code updated}/{@code unchanged} 是数，{@code extraDiscarded}/{@code missing} 是路径清单</h3>
 * <p>两者给用户的是不同动作：前两个只需知道"改了几个"（正文在库里、在导出包里），
 * 后两个必须知道<b>是哪几个</b>——{@code missing} 要"再点一次"，{@code extraDiscarded} 要
 * "把那几个也勾上重做"。只给数字，用户无从下手。</p>
 *
 * @param result         三态：{@code SUCCESS} / {@code PARTIAL} / {@code FAILED}
 * @param round          本次之后该任务的 {@code file_retry_round}（<b>只在真的写入时 +1</b>；
 *                       未返回/全越界/模型异常都不加，"继续重做"复用同一个额度池）
 * @param updated        实际写入并被采纳的路径数
 * @param unchanged      模型返回了、但内容与旧行逐字节相同（因此<b>没有写库</b>）的路径数
 * @param extraDiscarded 模型返回了、但用户没勾且内容<b>真的变了</b>、因此被丢弃的路径（未落库）
 * @param missing        用户勾了、但模型没返回的路径（行保持原样，{@code result} 因此不是 SUCCESS）
 */
public record FileRetryVO(String result, int round, int updated, int unchanged,
                          List<String> extraDiscarded, List<String> missing) {

    /** 勾选的路径全部回来了。 */
    public static final String SUCCESS = "SUCCESS";

    /** 有路径没回来，但已更新的部分已合并（<b>不回滚</b>）。 */
    public static final String PARTIAL = "PARTIAL";

    /** 模型什么都没给出，且一条都没更新；产物与调用前逐字节相同。 */
    public static final String FAILED = "FAILED";

    public FileRetryVO {
        extraDiscarded = extraDiscarded == null ? List.of() : List.copyOf(extraDiscarded);
        missing = missing == null ? List.of() : List.copyOf(missing);
    }

    /**
     * 按"勾选路径是否全部回来"定三态。
     *
     * <p>判据只有"回来没有"这一件事，<b>不掺 {@code updated}</b>：模型把旧内容原样回显是模型没改，
     * 不是这次重做失败——它返回了勾选的每一条，承诺兑现了（这种情形看 {@code unchanged}）。</p>
     *
     * @param updatedCount        实际写入的路径数
     * @param missingPaths        未返回的路径
     * @param modelGaveNothing    模型侧返回值为空（不是"少给了几条"，而是"什么都没给"）
     * @return 三态之一
     */
    public static String resultOf(int updatedCount, List<String> missingPaths, boolean modelGaveNothing) {
        if (modelGaveNothing && updatedCount == 0) {
            return FAILED;
        }
        if (missingPaths != null && !missingPaths.isEmpty()) {
            return PARTIAL;
        }
        return SUCCESS;
    }
}
