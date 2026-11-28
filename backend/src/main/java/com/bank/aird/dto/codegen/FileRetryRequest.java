package com.bank.aird.dto.codegen;

import java.util.List;
import java.util.Map;

/**
 * 「按文件重做」请求（{@code POST /api/v1/code-gen/tasks/{id}/retry-files}）。
 *
 * <p><b>只有被勾选的路径会被采纳</b>：模型可能顺手改别的文件，那些一律丢弃并留痕
 * （响应 {@code extraDiscarded}、任务行 {@code file_retry_extra_files}、审计）。
 * 越界判定看的是 <b>内容哈希</b>而不是"路径不在勾选集里"——见 {@code FileLevelRetryService}。</p>
 *
 * @param paths          要重做的文件路径（仓库内相对路径，必须都在该任务的产物里）；
 *                       空白项与重复项在服务层归一后丢弃，归一后为空即 400
 * @param expectedSha256 <b>可选</b>的乐观校验：{@code path → 期望的 sha256}。
 *                       传了就要求库内当前 sha256 与之逐字相同，不同即 409「产物已被改变，请刷新后重试」。
 *                       <b>为什么是映射而不是单个字符串</b>：一次可以勾多个文件，单个值只能覆盖一个；
 *                       只勾一个文件时这份映射就一个键，成本为零。不传 = 不做该校验。
 * @param reason         可选，用户填的"为什么要重做这几个文件"。<b>只进审计</b>，不参与任何判定——
 *                       它是事后复盘时唯一能解释"当时他在改什么"的东西，不能丢。
 */
public record FileRetryRequest(List<String> paths, Map<String, String> expectedSha256, String reason) {

    /** 归一化后的路径数（空白项不算）。仅用于日志/文案，不参与判定。 */
    public int requestedCount() {
        return paths == null ? 0 : (int) paths.stream()
                .filter(p -> p != null && !p.isBlank())
                .count();
    }
}
