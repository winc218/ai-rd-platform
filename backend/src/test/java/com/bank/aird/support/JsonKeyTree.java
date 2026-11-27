package com.bank.aird.support;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.SortedMap;
import java.util.TreeMap;

/**
 * JSON 响应的"形状"（key 路径 + 类型）提取与比对，用于零漂移判据（design D0）。
 *
 * <h3>为什么只比 key 与类型，不比 value</h3>
 * <p>{@code /detail} 里全是业务数据（id、时间戳、计数），两次调用必然不同。判据要问的是
 * "响应形状变了没有"，不是"数据变了没有"。</p>
 *
 * <h3>为什么 null 的类型是通配（这是本工具最容易写错的地方）</h3>
 * <p><b>本判据放过了什么（必须写明）</b>：它只证明"键的集合与嵌套形状没变"，
 * <b>不证明"每个字段的值类型稳定"</b>。某字段若从"有值"变成"恒 null"，本判据看不出来。</p>
 *
 * <p>同一个字段在一次采样里是 {@code null}、另一次是字符串，是完全正常的（业务数据会变）。
 * 若把 {@code null} 当成一种"类型"严格比对，D0 会因为数据波动而随机红——那种红会被人
 * 用"放宽断言"消掉，于是判据一起消失。所以规则是：<b>key 集合必须严格相等；
 * 类型只在两侧都非 null 时比对</b>。</p>
 *
 * <h3>路径写法</h3>
 * <ul>
 *   <li>对象字段：{@code parent.child}</li>
 *   <li>数组：{@code parent[]}（类型 array），元素里的字段：{@code parent[].child}</li>
 *   <li>数组元素形状取<b>并集</b>（同一 key 只留一条），所以"某个元素多了个字段"也会被抓到</li>
 * </ul>
 */
public final class JsonKeyTree {

    public static final String TYPE_NULL = "null";

    private JsonKeyTree() {
    }

    /**
     * 把一棵 JSON 树压成 {@code 路径 → 类型} 的有序表。
     *
     * @param root 根节点（通常是响应体里的 {@code data}）；null 返回空表
     * @return 按键名排序的路径表
     */
    public static SortedMap<String, String> flatten(JsonNode root) {
        SortedMap<String, String> out = new TreeMap<>();
        if (root != null && !root.isMissingNode()) {
            collect("", root, out);
        }
        return out;
    }

    private static void collect(String path, JsonNode node, SortedMap<String, String> out) {
        if (node == null) {
            return;
        }
        if (node.isObject()) {
            if (!path.isEmpty()) {
                out.put(path, "object");
            }
            node.fields().forEachRemaining(entry -> {
                String childPath = path.isEmpty() ? entry.getKey() : path + "." + entry.getKey();
                collect(childPath, entry.getValue(), out);
            });
            return;
        }
        if (node.isArray()) {
            out.put(path + "[]", "array");
            for (JsonNode element : node) {
                collect(path + "[]", element, out);
            }
            return;
        }
        out.put(path, typeOf(node));
    }

    private static String typeOf(JsonNode node) {
        if (node.isNull()) {
            return TYPE_NULL;
        }
        if (node.isTextual()) {
            return "string";
        }
        if (node.isNumber()) {
            return "number";
        }
        if (node.isBoolean()) {
            return "boolean";
        }
        return node.getNodeType().name().toLowerCase(java.util.Locale.ROOT);
    }

    /**
     * 两个形状表的差异描述（空列表 = 完全一致）。
     *
     * @param baseline 基线（已提交的快照）
     * @param actual   本次实际响应
     * @return 人可读的差异行：多了哪些 key、少了哪些 key、哪些 key 的类型变了
     */
    public static List<String> diff(SortedMap<String, String> baseline, SortedMap<String, String> actual) {
        List<String> problems = new ArrayList<>();
        Set<String> extra = new LinkedHashSet<>(actual.keySet());
        extra.removeAll(baseline.keySet());
        Set<String> missing = new LinkedHashSet<>(baseline.keySet());
        missing.removeAll(actual.keySet());
        if (!extra.isEmpty()) {
            problems.add("多了字段：" + extra);
        }
        if (!missing.isEmpty()) {
            problems.add("少了字段：" + missing);
        }
        for (Map.Entry<String, String> entry : baseline.entrySet()) {
            String actualType = actual.get(entry.getKey());
            if (actualType == null) {
                continue;   // 已在"少了字段"里报过
            }
            if (TYPE_NULL.equals(entry.getValue()) || TYPE_NULL.equals(actualType)) {
                continue;   // null 通配：数据会变，同一字段的 null/非 null 都算合法
            }
            if (!entry.getValue().equals(actualType)) {
                problems.add("字段 " + entry.getKey() + " 的类型变了：" + entry.getValue() + " → " + actualType);
            }
        }
        return problems;
    }
}
