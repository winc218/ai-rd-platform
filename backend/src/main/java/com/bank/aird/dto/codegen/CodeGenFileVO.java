package com.bank.aird.dto.codegen;

import com.bank.aird.entity.CodeGenFile;

import java.nio.charset.StandardCharsets;

/**
 * 一个已落库的生成产物（P0-2 按文件重做的<b>勾选列表项</b>）。
 *
 * <h3>为什么必须有一个"只读列表"端点</h3>
 * <p>本需求之前，{@code code_gen_file} 里到底有哪些文件，前端<b>没有任何地方可查</b>：
 * 只有详情（元数据）、{@code artifacts-rejected}（被拒明细）、{@code outbox}（分支真实内容）
 * 和 {@code patch-bundle}（整包 zip）。没有列表，用户就没有地方勾文件，"按文件重做"这个功能
 * 在界面上根本没有入口。</p>
 *
 * <h3>为什么<b>不含</b> {@code content}</h3>
 * <p>一个任务二三十个文件、每个几百行，把源码整包吐给列表页有三处代价：
 * ① 列表页只是给人做多选，不需要正文；② 一次详情刷新就传几百 KB；
 * ③ 正文一旦出现在列表响应里，下一个人的自然动作是"顺手在这里预览"，
 * 于是这个端点的语义从"清单"漂成"内容接口"，而它<b>没有</b>任何为正文设计的护栏
 * （分页、大小上限、按文件鉴权）。要预览就单开一个"按单文件取内容"的端点，
 * 别往列表里塞。</p>
 *
 * @param path       仓库内相对路径（{@code code_gen_file.file_path}，{@code (task_id, file_path)} 唯一）
 * @param sha256     内容的 SHA-256（小写十六进制）；删改前用来做 {@code expectedSha256} 乐观校验
 * @param changeHint {@code create} / {@code update} / {@code delete} / {@code BINARY_UNSUPPORTED}
 *                   （{@code BINARY_UNSUPPORTED} = 平台不保存内容，<b>不可被选为重做目标</b>）
 * @param size       内容字节数（UTF-8）；<b>可空</b>，见 {@link #of(CodeGenFile)}
 */
public record CodeGenFileVO(String path, String sha256, String changeHint, Integer size) {

    /**
     * 从库行构造。
     *
     * <p><b>{@code size} 在内容为空时返回 {@code null} 而不是 0</b>：{@code content == null} 有两种
     * 情形（二进制行、删除项），它们<b>不是</b>"零字节的空文件"。写成 0 会让页面显示"0 B"，
     * 而用户据此会以为这个文件是空的、可以随便重做——它恰恰是不能重做的那一类。</p>
     */
    public static CodeGenFileVO of(CodeGenFile row) {
        if (row == null) {
            return null;
        }
        String content = row.getContent();
        return new CodeGenFileVO(
                row.getFilePath(),
                row.getSha256(),
                row.getChangeHint(),
                content == null ? null : content.getBytes(StandardCharsets.UTF_8).length);
    }
}
