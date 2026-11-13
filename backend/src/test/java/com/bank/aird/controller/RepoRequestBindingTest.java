package com.bank.aird.controller;

import com.bank.aird.dto.repo.RepoCreateRequest;
import com.bank.aird.dto.repo.RepoUpdateRequest;
import com.bank.aird.enums.RepoType;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/**
 * 仓库请求体的 <b>JSON 绑定</b>契约（{@code provider} 进得去、老报文不被破坏）。
 *
 * <p><b>为什么要单独测这一层</b>：{@code RepoProviderContractTest} 是直接 new record 调 Service，
 * 它证明的是「字段在 Java 层可达」，证明不了「字段在 HTTP 层可达」。给 record 追加一个主构造函数
 * 之外<b>又保留了一个兼容构造</b>之后，Jackson 的绑定行为就取决于它怎么挑构造器——
 * 这一步走错，接口要么拒收 {@code provider}，要么在报文缺字段时给 {@code null} 之外的东西，
 * 而单测与端到端页面都不会立刻暴露：前者报 400 看起来像「参数校验」，
 * 后者要等重建仓库时才发现平台被悄悄改掉。</p>
 *
 * <p>用容器里的 {@link ObjectMapper}（不是 new 一个默认的），因为它才带上了本项目的
 * 模块、命名策略与宽松配置——用默认实例测通、上线仍可能挂。</p>
 */
@SpringBootTest
class RepoRequestBindingTest {

    @Autowired
    private ObjectMapper objectMapper;

    // ---------- 创建请求 ----------

    @Test
    void createRequestBindsProviderFromJson() throws Exception {
        String json = """
                {"name":"仓库A","repoKey":"prov-bind","gitlabUrl":"https://github.com/winc218/prov-bind",
                 "projectId":"winc218/prov-bind","type":"BACKEND","provider":"GITHUB"}
                """;
        RepoCreateRequest req = objectMapper.readValue(json, RepoCreateRequest.class);

        assertEquals("GITHUB", req.provider(), "报文里带 provider 必须能绑进来");
        assertEquals(RepoType.BACKEND, req.type());
        assertEquals("prov-bind", req.repoKey(), "追加字段不能打乱既有字段的绑定");
    }

    @Test
    void createRequestWithoutProviderBindsNull() throws Exception {
        String json = """
                {"name":"仓库B","repoKey":"prov-old","gitlabUrl":"https://gitlab.example/x",
                 "projectId":"g/x","type":"BACKEND"}
                """;
        RepoCreateRequest req = objectMapper.readValue(json, RepoCreateRequest.class);

        assertNull(req.provider(), "老报文不带 provider 应绑成 null，由 Service 归一化为 GITLAB");
        assertEquals("g/x", req.projectId());
    }

    // ---------- 更新请求 ----------

    @Test
    void updateRequestBindsProviderFromJson() throws Exception {
        RepoUpdateRequest req = objectMapper.readValue(
                """
                        {"name":"新名字","provider":"github"}
                        """, RepoUpdateRequest.class);

        assertEquals("新名字", req.name());
        assertEquals("github", req.provider(), "归一化留给 Service 做，绑定层原样透传（避免两处各归一一次）");
    }

    @Test
    void updateRequestWithoutProviderBindsNull() throws Exception {
        RepoUpdateRequest req = objectMapper.readValue(
                """
                        {"name":"只改名字"}
                        """, RepoUpdateRequest.class);

        assertNull(req.provider(), "update 不带 provider 必须绑成 null（=不修改），不能被绑成默认值");
        assertEquals("只改名字", req.name());
    }

    @Test
    void updateRequestBindsAllFieldsWhenPresent() throws Exception {
        RepoUpdateRequest req = objectMapper.readValue(
                """
                        {"name":"n","gitlabUrl":"https://github.com/o/r","projectId":"o/r",
                         "defaultBranch":"main","responsibility":"职责","techStack":"Java17",
                         "type":"FRONTEND","authMode":"TOKEN","credentialRef":"ref-1",
                         "ownerId":7,"provider":"GITHUB"}
                        """, RepoUpdateRequest.class);

        assertEquals("n", req.name());
        assertEquals("o/r", req.projectId());
        assertEquals("main", req.defaultBranch());
        assertEquals(RepoType.FRONTEND, req.type());
        assertEquals("ref-1", req.credentialRef());
        assertEquals(7L, req.ownerId());
        assertEquals("GITHUB", req.provider(), "11 个字段要能一起绑，追加的 provider 不能顶掉别的");
    }
}
