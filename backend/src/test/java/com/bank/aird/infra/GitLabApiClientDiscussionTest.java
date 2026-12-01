package com.bank.aird.infra;

import com.bank.aird.common.BusinessException;
import com.bank.aird.config.GitLabConfig;
import com.bank.aird.entity.MrReviewNote;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code getMergeRequestDiscussions} 的<b>解析与分页</b>判据（AC7 / AC20 / AC11 的客户端半边）。
 *
 * <p><b>为什么 mock 播原始 JSON 而不是解析好的结果</b>：本类的每个断言都在检查"从 wire 格式读出什么"。
 * 若 mock 直接给 {@link GitLabApiClient.DiscussionNote}，解析那段代码在本用例里<b>一次都不会执行</b>——
 * 这个仓在 {@code getCommit} 上已经栽过一次（单 commit 响应里没有 {@code diff}，mock 里怎么塞代码就怎么读，
 * 两边一起错，直到实机才暴露）。所以这里塞的是 GitLab 真实形状的 JSON。</p>
 *
 * <p><b>为什么分页要断言 {@code pagesFetched}</b>：AC20 的数字是"250 条 → 3 次请求"。
 * 若复用只认 {@code X-Next-Page} 的 {@code callArrayPaged}，mock 下拿不到页头，只会请求 1 次，
 * 结果<b>静默</b>变成"只拉了 100 条"——没有报错、没有告警，只有少收的意见。</p>
 */
class GitLabApiClientDiscussionTest {

    private static final String PROJECT = "9900";
    private static final String MR = "7";

    private final ObjectMapper mapper = new ObjectMapper();
    private GitLabApiClient client;

    @BeforeEach
    void setUp() {
        GitLabConfig config = new GitLabConfig();
        config.setMock(true);
        client = new GitLabApiClient(config);
        client.resetMock();
    }

    @Test
    @DisplayName("AC7/AC20 六种真实形状：行内新增/行内删除/后续回复/整体评论/系统消息/结构异常")
    void sixCasesAreParsedAccordingToContract() throws Exception {
        client.simulateMockDiscussions(PROJECT, MR, fixture("discussions-6cases.json"));

        GitLabApiClient.DiscussionsResult result = client.getMergeRequestDiscussions(PROJECT, MR, "token");

        assertEquals(5, result.notes().size(), "5 条人写的意见（3 个讨论里的 4 条行内 + 1 条整体）");
        assertEquals(1, result.skippedSystem(), "系统消息不进结果，但要单独计数——否则用户无法解释"
                + "「GitLab 上有 6 条、平台只多了 5 条」");
        assertEquals(1, result.failed(), "缺 id 的那条只能丢，且只丢该条：整批不能失败");
        assertEquals(1, result.pagesFetched(), "6 个 discussion < per_page=100，一次就够");

        GitLabApiClient.DiscussionNote added = find(result.notes(), 2001);
        assertEquals(MrReviewNote.TYPE_DIFF, added.noteType());
        assertEquals("src/main/java/com/bank/order/pay/PayService.java", added.filePath());
        assertEquals(Integer.valueOf(42), added.lineNumber(), "new_line 优先");
        assertEquals("reviewer.li", added.authorUsername());
        assertTrue(added.body().contains("没判空"), "正文必须原文照抄");
        assertEquals(Boolean.FALSE, added.resolved(), "resolvable=true 时照抄 resolved=false");
        assertEquals(Instant.parse("2024-05-06T09:12:31Z"), added.gitlabCreatedAt());
        assertNotNull(added.discussionId(), "discussion_id 要留住，它是同一条讨论的归并键");

        GitLabApiClient.DiscussionNote deleted = find(result.notes(), 2002);
        assertEquals(MrReviewNote.TYPE_DIFF, deleted.noteType());
        assertEquals("src/main/java/com/bank/order/settle/SettleService.java", deleted.filePath(),
                "new_path 缺失时必须回退 old_path，否则删除行的意见会丢文件");
        assertEquals(Integer.valueOf(15), deleted.lineNumber(), "new_line 为空则回退 old_line");

        GitLabApiClient.DiscussionNote reply = find(result.notes(), 2004);
        assertEquals(find(result.notes(), 2003).discussionId(), reply.discussionId(),
                "同一讨论的后续回复是独立的两行，但 discussion_id 必须相同（否则页面无法归并）");

        GitLabApiClient.DiscussionNote overall = find(result.notes(), 2005);
        assertEquals(MrReviewNote.TYPE_OVERALL, overall.noteType(), "无 position → 整体评论，不许丢弃（AC7）");
        assertNull(overall.filePath());
        assertNull(overall.lineNumber());
        assertNull(overall.resolved(), "resolvable=false → null（不适用），绝不能是 false —— "
                + "那等于平台替 GitLab 判定「未解决」（PRD U2）");
    }

    @Test
    @DisplayName("AC20 250 条 × per_page=100 → 落 250 条、共请求 3 页后停（不是 1 次、不是死循环）")
    void twoHundredFiftyNotesTakeThreePages() {
        List<JsonNode> seeded = new ArrayList<>();
        for (int i = 0; i < 250; i++) {
            seeded.add(oneNoteDiscussion(3000 + i, i));
        }
        client.simulateMockDiscussions(PROJECT, MR, seeded);

        GitLabApiClient.DiscussionsResult result = client.getMergeRequestDiscussions(PROJECT, MR, "token");

        assertEquals(250, result.notes().size(), "一条都不能少");
        assertEquals(3, result.pagesFetched(),
                "100/100/50 —— 第 3 页不满 100 即停。若这里是 1，说明复用了只认 X-Next-Page 的旧翻页；"
                        + "若是 4，说明没做「本页不满即停」，白打一次空页");
        assertEquals(0, result.failed());
        assertEquals(0, result.skippedSystem());
    }

    @Test
    @DisplayName("页数护栏：上游永远返满页时，到 MAX_DISCUSSION_PAGES 就停（不死循环）")
    void stopsAtPageCapWhenUpstreamAlwaysReturnsFullPages() {
        List<JsonNode> seeded = new ArrayList<>();
        for (int i = 0; i < 5100; i++) {
            seeded.add(oneNoteDiscussion(100000 + i, i));
        }
        client.simulateMockDiscussions(PROJECT, MR, seeded);

        GitLabApiClient.DiscussionsResult result = client.getMergeRequestDiscussions(PROJECT, MR, "token");

        assertEquals(50, result.pagesFetched(), "50 页封顶（50 × 100 = 5000 条）");
        assertEquals(5000, result.notes().size(), "取到多少算多少，如实返回，不假装是全量");
    }

    @Test
    @DisplayName("AC11 客户端半边：拉取失败必须抛，不能落成空列表")
    void failureIsThrownNotSwallowed() {
        client.simulateMockDiscussionsFailure(PROJECT, MR, "GitLab 返回 500");

        BusinessException ex = assertThrows(BusinessException.class,
                () -> client.getMergeRequestDiscussions(PROJECT, MR, "token"));

        assertEquals(502, ex.getCode(), "上游不可用 → 502/503 一类，不是 400「你参数错了」");
        assertTrue(ex.getMessage().contains("500"), "原因要能被页面显示出来：拉取失败：<原因>");
    }

    @Test
    @DisplayName("AC12 口径：一次拉取只记一条调用（后续限流判据数得清）")
    void callLogRecordsOnce() {
        client.simulateMockDiscussions(PROJECT, MR, List.of());

        client.getMergeRequestDiscussions(PROJECT, MR, "token");

        List<String> log = client.callLog().stream()
                .filter(e -> e.startsWith("getMergeRequestDiscussions")).toList();
        assertEquals(1, log.size(), "多页是内部循环，对外只算一次调用：" + log);
        assertEquals("getMergeRequestDiscussions " + PROJECT + " " + MR, log.get(0));
    }

    @Test
    @DisplayName("没有 MR iid 时不发请求（空结果，不是「全量」）")
    void blankMrIidReturnsEmptyWithoutCall() {
        GitLabApiClient.DiscussionsResult result = client.getMergeRequestDiscussions(PROJECT, " ", "token");

        assertEquals(0, result.notes().size());
        assertEquals(0, result.pagesFetched());
        assertTrue(client.callLog().isEmpty(), "连调用都不该发生：" + client.callLog());
    }

    // ==================== 脚手架 ====================

    private GitLabApiClient.DiscussionNote find(List<GitLabApiClient.DiscussionNote> notes, long id) {
        return notes.stream()
                .filter(n -> n.gitlabNoteId() == id)
                .findFirst()
                .orElseThrow(() -> new AssertionError("结果里缺少 note " + id + "，实得 "
                        + notes.stream().map(GitLabApiClient.DiscussionNote::gitlabNoteId).toList()));
    }

    private List<JsonNode> fixture(String name) throws Exception {
        try (InputStream in = getClass().getResourceAsStream("/fixtures/gitlab/" + name)) {
            assertNotNull(in, "夹具缺失：fixtures/gitlab/" + name);
            JsonNode root = mapper.readTree(in);
            assertTrue(root.isArray(), "夹具根必须是数组：" + name);
            List<JsonNode> list = new ArrayList<>();
            ((ArrayNode) root).forEach(list::add);
            return list;
        }
    }

    /** 造一个「一条行内意见」的 discussion（分页用例只需要数量，字段取最小值）。 */
    private JsonNode oneNoteDiscussion(long noteId, int index) {
        ObjectNode note = mapper.createObjectNode();
        note.put("id", noteId);
        note.put("body", "第 " + index + " 条意见");
        note.putObject("author").put("username", "reviewer.li");
        note.put("created_at", "2024-05-06T09:12:31.000Z");
        note.put("updated_at", "2024-05-06T09:12:31.000Z");
        note.put("system", false);
        note.put("resolvable", true);
        note.put("resolved", false);
        ObjectNode position = note.putObject("position");
        position.put("old_path", "src/A.java");
        position.put("new_path", "src/A.java");
        position.put("new_line", 1);

        ObjectNode discussion = mapper.createObjectNode();
        discussion.put("id", "d" + index);
        discussion.putArray("notes").add(note);
        return discussion;
    }

    @Test
    @DisplayName("解析不依赖 note 的 body/note 字段名二选一：REST 用 body、webhook 用 note")
    void bodyFieldFallsBackToNoteField() {
        ObjectNode note = mapper.createObjectNode();
        note.put("id", 4001);
        note.put("note", "只有 note 字段的旧形状");
        note.putObject("author").put("username", "reviewer.li");
        note.put("created_at", "2024-05-06T09:12:31.000Z");
        note.put("updated_at", "2024-05-06T09:12:31.000Z");
        ObjectNode discussion = mapper.createObjectNode();
        discussion.put("id", "d-note-field");
        discussion.putArray("notes").add(note);

        client.simulateMockDiscussions(PROJECT, MR, List.of(discussion));
        GitLabApiClient.DiscussionsResult result = client.getMergeRequestDiscussions(PROJECT, MR, "token");

        assertEquals(1, result.notes().size());
        assertEquals("只有 note 字段的旧形状", result.notes().get(0).body(),
                "正文是审计证据：字段名换了就要读错成空串，而空串在页面上只是「这条意见写得短」");
        assertFalse(result.notes().get(0).body().isBlank());
    }
}
