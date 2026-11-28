package com.bank.aird.dto.codegen;

import java.util.List;

/**
 * 确认改动计划（P0-1）。
 *
 * <h3>为什么传"保留哪些"，而不是"去掉哪些"</h3>
 * <p>这是刻意的取舍：网络截断、客户端 bug、前端漏传，都会让这个字段变成空。
 * 传"保留"时，空 = 一个都不留 → 服务端<b>直接 400 拒绝</b>，不花钱；
 * 传"去掉"时，空 = 什么都没去掉 → <b>静默全量生成</b>，付了整份 token 而用户以为他只批了几个文件。
 * 同一个空值，两种后果，选那个会失败得响亮的。</p>
 *
 * @param paths  人要保留的路径（<b>必须非空</b>，且必须是计划里已有的路径）
 * @param reason 确认备注（可空，进审计）
 */
public record ChangePlanConfirmRequest(List<String> paths, String reason) {
}
