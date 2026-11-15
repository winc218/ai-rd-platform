package com.bank.aird.service;

import com.bank.aird.ai.SpecPreReviewReader;
import com.bank.aird.common.IdGenerator;
import com.bank.aird.entity.SpecDocument;
import com.bank.aird.enums.DocStatus;
import com.bank.aird.repository.SpecDocumentRepository;
import com.bank.aird.repository.TemplateRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/**
 * 需规读侧（{@code GET /requirements/{id}/spec}）必须把 ③ 预评审结果一起带出来的契约。
 *
 * <p>用户撞到的现象：预评审跑完、留痕也在，**刷新页面意见就没了**，像从没评过。
 * 原因不是没数据，是读侧没把它接出来——`toVO` 只回 aiMode/signature。</p>
 *
 * <p>这里钉两件事：</p>
 * <ol>
 *   <li>有留痕时 `preReview` 是那条意见（含版本号，供前端判断是否过期）；</li>
 *   <li>没有留痕时 `preReview` **键仍存在且为 null**——键时有时无会让前端
 *       到处写 `'preReview' in vo`，而"没有值"和"没有这个字段"在 TS 里是两回事。</li>
 * </ol>
 */
class SpecDocReadPreReviewContractTest {

    private SpecPreReviewReader reader;
    private SpecDocService service;

    @BeforeEach
    void setUp() {
        reader = mock(SpecPreReviewReader.class);
        service = new SpecDocService(
                mock(SpecDocumentRepository.class),
                mock(TemplateRepository.class),
                mock(MockAiService.class),
                mock(HtmlSanitizerService.class),
                mock(com.bank.aird.ai.AiGateway.class),
                mock(com.bank.aird.ai.AiArtifactSignature.class),
                mock(com.bank.aird.repository.RequirementRepository.class),
                reader,
                mock(IdGenerator.class));
    }

    private static SpecDocument doc(long id, int version) {
        SpecDocument doc = new SpecDocument();
        doc.setId(id);
        doc.setRequirementId(1L);
        doc.setVersion(version);
        doc.setContentHtml("<p>正文</p>");
        doc.setContentMarkdown("正文");
        doc.setStatus(DocStatus.EDITING);
        doc.setAiMode("REAL");
        return doc;
    }

    @Test
    void preReviewIsExposedWhenLogExists() {
        Map<String, Object> persisted = new LinkedHashMap<>();
        persisted.put("specVersion", 3);
        persisted.put("score", 78);
        persisted.put("decision", "CONDITIONAL");
        persisted.put("execStatus", "SUCCESS");
        when(reader.latest(1L, 3)).thenReturn(persisted);

        Map<String, Object> vo = service.toVO(doc(9L, 3));

        assertTrue(vo.containsKey("preReview"), "preReview 键必须存在");
        @SuppressWarnings("unchecked")
        Map<String, Object> got = (Map<String, Object>) vo.get("preReview");
        assertEquals(persisted, got, "读侧原样带出读取器给的结构，不再二次拼装");
    }

    @Test
    void preReviewKeyExistsButNullWhenNoLog() {
        when(reader.latest(any(), anyInt())).thenReturn(null);

        Map<String, Object> vo = service.toVO(doc(9L, 3));

        assertTrue(vo.containsKey("preReview"), "没有留痕时键仍要在，值为 null");
        assertNull(vo.get("preReview"));
    }

    /** 读侧必须按**当前文档版本**去问，不能问「这需求最近一条」。 */
    @Test
    void readerIsAskedWithCurrentDocVersion() {
        when(reader.latest(any(), anyInt())).thenReturn(null);

        service.toVO(doc(9L, 7));

        org.mockito.Mockito.verify(reader).latest(1L, 7);
    }
}
