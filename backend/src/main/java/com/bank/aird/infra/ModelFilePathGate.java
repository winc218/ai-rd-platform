package com.bank.aird.infra;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * 模型产物路径闸门：判断模型给出的 {@code files[].fileName} 是否可信到可以提交进仓库。
 *
 * <p><b>纯函数，无 IO</b>：不读仓库、不查数据库、不碰 Spring 上下文。这样才能在
 * 「还没提交任何东西」之前就把整批文件判一遍，也才能被表驱动测试完整覆盖。</p>
 *
 * <p><b>为什么需要它</b>：模型返回的 {@code files[]} 里 {@code fileName} 允许缺失，
 * {@link com.bank.aird.ai.SkillOutputAdapter} 会补成 {@code unknown-<i>}。那个名字让「落库」
 * 这一步成立，但<b>绝不能拿去提交仓库</b>——它会把文件写到仓库根下某个 {@code unknown-3}，
 * 或者被当成相对路径穿越出去。</p>
 *
 * <p><b>为什么任一文件不合格就整批阻断</b>：一次提交的原子单位是<b>任务</b>，不是文件。
 * 一个特性的 Service + Controller + 测试互相引用，提交一半必然编译不过；而用户看到
 * 「部分成功」比看到「失败」更难判断该做什么。所以这里不做「可信的先提交」。</p>
 *
 * <h3>刻意不做的判定</h3>
 * <ul>
 *   <li><b>不要求 {@code src/main/java/} 前缀</b>：模型会合法地改 {@code pom.xml}、
 *       {@code application.yml}、迁移 {@code *.sql}。</li>
 *   <li><b>不设扩展名白名单</b>：本平台不做完整仓库体检，只回答「这条路径是否指向
 *       仓库内的一个确定位置」。扩展名对不对是编译器和评审的事。</li>
 *   <li><b>不看 {@code content} 与 {@code action}</b>：内容是否为空不是路径问题；
 *       {@code changeType} 的处置在 {@link CommitFileActions}，这里不重复判断。</li>
 * </ul>
 */
public final class ModelFilePathGate {

    /** 单条路径长度上限。GitLab 与 GitHub 对路径都有上限，256 是取严的那个。 */
    public static final int MAX_PATH_LENGTH = 256;

    /** 适配器兜底补出来的占位名形态（{@code unknown-0}、{@code unknown-12}）。 */
    private static final String PLACEHOLDER_PATTERN = "^unknown-\\d+$";

    /** Windows 盘符前缀。 */
    private static final String DRIVE_LETTER_PATTERN = "^[A-Za-z]:.*";

    private ModelFilePathGate() {
    }

    /**
     * 校验一批文件路径。
     *
     * @param files 模型给出的文件（可为 {@code null}）
     * @return 判定结果；{@link Verdict#blocked()} 为真时调用方必须阻断整批
     */
    public static Verdict validate(List<GateFile> files) {
        if (files == null || files.isEmpty()) {
            // 空 files[] 不是「没什么要提交」，是「模型没产出」。调用方要按失败处理。
            return new Verdict(List.of(), List.of());
        }

        List<GateFile> accepted = new ArrayList<>();
        List<Rejection> rejected = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();

        for (GateFile file : files) {
            if (file == null) {
                rejected.add(new Rejection("", "文件条目为空（模型返回了空对象）"));
                continue;
            }
            String raw = file.path();
            String reason = reasonOf(raw);
            if (reason == null) {
                // 反斜杠归一为 / 后再判，回写归一后的路径：调用方拿到的必须是可直接提交的形态。
                String normalized = normalize(raw);
                if (seen.contains(normalized)) {
                    reason = "同批出现重复路径（归一后为 " + normalized + "），两者会互相覆盖";
                } else {
                    seen.add(normalized);
                    accepted.add(new GateFile(normalized, file.content(), file.action()));
                    continue;
                }
            }
            rejected.add(new Rejection(raw == null ? "" : raw, reason));
        }
        return new Verdict(accepted, rejected);
    }

    /**
     * 返回拒绝原因；{@code null} 表示这条路径可信。
     *
     * <p>顺序有意义：控制字符 → 空白 → 归一 → 长度 → UNC → 绝对路径 → 盘符 → 穿越段 → 占位名。
     * 先查控制字符是因为它会让后面的字符串比较都不可靠。</p>
     */
    private static String reasonOf(String raw) {
        if (raw == null) {
            return "路径为空（模型未给出文件名）";
        }
        if (hasControlChar(raw)) {
            return "路径含控制字符，不能写进仓库";
        }
        if (raw.isBlank()) {
            return "路径为空白（模型未给出文件名）";
        }
        String normalized = normalize(raw);
        if (normalized.length() > MAX_PATH_LENGTH) {
            return "路径过长（" + normalized.length() + " 字符，上限 " + MAX_PATH_LENGTH + "）";
        }
        if (normalized.startsWith("//")) {
            return "路径以 // 开头（UNC 网络路径），不是仓库内路径";
        }
        if (normalized.startsWith("/")) {
            return "路径以 / 开头（绝对路径），不是仓库内相对路径";
        }
        if (normalized.matches(DRIVE_LETTER_PATTERN)) {
            return "路径带盘符（如 C:），不是仓库内相对路径";
        }
        for (String segment : normalized.split("/", -1)) {
            if (".".equals(segment)) {
                return "路径含 . 段（当前目录），指向不明确";
            }
            if ("..".equals(segment)) {
                return "路径含 ..（可能穿越到仓库外）";
            }
        }
        String fileName = normalized.substring(normalized.lastIndexOf('/') + 1);
        if (fileName.matches(PLACEHOLDER_PATTERN)) {
            return "占位文件名（模型未给出路径），不能作为仓库路径";
        }
        return null;
    }

    /** 反斜杠归一为斜杠。只做这一件事，不做 trim（首尾空格由空白判定处理）。 */
    private static String normalize(String raw) {
        return raw.replace('\\', '/');
    }

    private static boolean hasControlChar(String s) {
        return s.codePoints().anyMatch(Character::isISOControl);
    }

    /**
     * 判定结果。
     *
     * @param accepted 通过校验的文件（路径已归一为 {@code /}）
     * @param rejected 被拒的文件与原因；{@code reason} 是给人看的中文，会出现在页面上
     */
    public record Verdict(List<GateFile> accepted, List<Rejection> rejected) {

        public Verdict {
            accepted = List.copyOf(accepted);
            rejected = List.copyOf(rejected);
        }

        /**
         * 是否必须阻断整批。
         *
         * <p>两种情形都算阻断：<b>有任何一个被拒</b>（不做部分提交），
         * 以及<b>一个都没通过</b>（空输入不是空操作，是失败）。</p>
         */
        public boolean blocked() {
            return !rejected.isEmpty() || accepted.isEmpty();
        }
    }

    /**
     * 模型给出的单个文件。
     *
     * @param path    模型给的原始路径
     * @param content 文件内容（本闸门不判，原样透传给 accepted）
     * @param action  变更类型（本闸门不判，处置在 {@link CommitFileActions}）
     */
    public record GateFile(String path, String content, String action) {
    }

    /**
     * 一条拒绝记录。
     *
     * @param rawPath 模型给的原始名字（保留原样，用户才认得出是哪个文件出问题）
     * @param reason  人能看懂的中文原因，<b>会直接出现在页面上</b>
     */
    public record Rejection(String rawPath, String reason) {
    }
}
