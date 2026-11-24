package com.bank.aird.service.codegen;

import java.util.List;

/**
 * 极简 unified diff 生成器（<b>不引第三方库</b>）。
 *
 * <h3>为什么不用现成的 diff 算法</h3>
 * <p>补丁包的用途是「让 {@code git apply} 把文件变成平台生成的那一份」。对这个目标来说，
 * <b>逐行最小编辑距离没有意义</b>——把整份旧文件删掉、整份新文件加上去，同样能得到正确结果，
 * 而且不会出现"算法挑了一条 git 不认的编辑路径"。所以这里生成的是<b>单 hunk 全量替换</b>。</p>
 *
 * <h3>git 挑得最狠的两处（必须精确）</h3>
 * <ol>
 *   <li><b>行尾</b>：内容里的行是什么样就原样搬，不做换行归一（CRLF 就是 CRLF）；</li>
 *   <li><b>文件末尾没有换行</b>：必须输出 {@code \ No newline at end of file}，位置在<b>该侧最后一行之后</b>。
 *       少一行标记，git 会把文件末尾补一个换行——内容就与平台生成的不一致了（P3 会如实报出来，
 *       但那时人已经提交完了）。</li>
 * </ol>
 *
 * <p><b>零字节新文件是个例外：不出 hunk。</b>两侧都没有行时输出 {@code @@ -0,0 +0,0 @@} 后面接零行内容，
 * git 会判 {@code corrupt patch} 并拒绝创建文件。git 自己给空文件的补丁也只有 {@code new file mode}，
 * 没有 hunk。</p>
 */
final class UnifiedDiff {

    private UnifiedDiff() {
    }

    /**
     * 生成一个文件的补丁。
     *
     * @param path       仓库内相对路径（正斜杠）
     * @param oldContent 基线内容（新增文件传 {@code null}）
     * @param newContent 生成内容（删除文件传 {@code null}）
     * @return unified diff 文本（以 {@code \n} 分隔）
     */
    static String build(String path, String oldContent, String newContent) {
        boolean isNew = oldContent == null;
        boolean isDelete = newContent == null;
        Side oldSide = split(oldContent);
        Side newSide = split(newContent);

        StringBuilder sb = new StringBuilder();
        sb.append("diff --git a/").append(path).append(" b/").append(path).append('\n');
        if (isNew) {
            sb.append("new file mode 100644\n");
        } else if (isDelete) {
            sb.append("deleted file mode 100644\n");
        }
        sb.append(isNew ? "--- /dev/null\n" : "--- a/" + path + "\n");
        sb.append(isDelete ? "+++ /dev/null\n" : "+++ b/" + path + "\n");
        // 【零字节新文件】两侧都没有行时**不出 hunk**。
        // 出了就是 `@@ -0,0 +0,0 @@` 后面一行内容都没有，git apply 直接判
        // `error: corrupt patch at line N`，文件根本不会创建（而且是 apply 序列里
        // 半途失败——p1 打上了、p2 没打上，人看到的是一棵打了一半的树）。
        // git 自己给空文件生成的补丁也只有 `new file mode` + `index`，没有 hunk。
        if (oldSide.lines.isEmpty() && newSide.lines.isEmpty()) {
            return sb.toString();
        }
        // 全量替换：旧文件整体删、新文件整体加
        sb.append("@@ -").append(oldSide.lines.isEmpty() ? "0,0" : "1," + oldSide.lines.size())
                .append(' ')
                .append('+').append(newSide.lines.isEmpty() ? "0,0" : "1," + newSide.lines.size())
                .append(" @@\n");
        for (String line : oldSide.lines) {
            sb.append('-').append(line).append('\n');
        }
        if (oldSide.noTrailingNewline && !oldSide.lines.isEmpty()) {
            sb.append("\\ No newline at end of file\n");
        }
        for (String line : newSide.lines) {
            sb.append('+').append(line).append('\n');
        }
        if (newSide.noTrailingNewline && !newSide.lines.isEmpty()) {
            sb.append("\\ No newline at end of file\n");
        }
        return sb.toString();
    }

    /**
     * 内容 → 行。
     *
     * @param content 内容（{@code null} = 该侧不存在）
     */
    private record Side(List<String> lines, boolean noTrailingNewline) {
    }

    private static Side split(String content) {
        if (content == null || content.isEmpty()) {
            return new Side(List.of(), false);
        }
        boolean noTrailingNewline = !content.endsWith("\n");
        // 只看 '\n'：CRLF 里的 '\r' 属于行内容的一部分，必须原样保留（git 就是这么比的）
        String body = noTrailingNewline ? content : content.substring(0, content.length() - 1);
        return new Side(List.of(body.split("\n", -1)), noTrailingNewline);
    }
}
