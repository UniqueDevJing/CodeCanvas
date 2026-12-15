package com.codecanvas.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codecanvas.project.Project;
import com.codecanvas.project.ProjectFile;
import com.codecanvas.project.ProjectService;
import com.codecanvas.security.UserAuthService;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 项目归属鉴权的集成测试（越权必须 403）。
 *
 * <p>改造前 {@code ProjectController} / {@code DeployController} 下任何登录用户都能列出、
 * 读取、改名、部署、回滚<b>所有</b>项目——这里把"用户 A 不能碰用户 B 的项目"钉成行为。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "codecanvas.storage.dir=target/test-data-ownership",
        "codecanvas.llm.mode=mock",
        "codecanvas.auth.users=alice:pw1,bob:pw2",
        "codecanvas.api.key=test-shared-key",
        "spring.ai.mcp.server.enabled=false"
})
class ProjectOwnershipIntegrationTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserAuthService userAuth;

    @Autowired
    private ProjectService projectService;

    private String token(String username, String password) {
        return userAuth.login(username, password).orElseThrow();
    }

    private Project aliceProjectWithContent() {
        Project project = projectService.create("做一个记账小工具", "alice");
        return projectService.saveVersion(project,
                List.of(new ProjectFile("index.html",
                        "<!DOCTYPE html><html><body><h1>alice 的记账本</h1></body></html>")),
                "首版", "做一个记账小工具", 0, 0.0, 10L, 20L, "mock", "标准");
    }

    @Test
    @DisplayName("用户 B 读取用户 A 的项目 → 403；A 自己读取 → 200")
    void otherUserCannotReadProject() throws Exception {
        Project project = aliceProjectWithContent();

        mockMvc.perform(get("/api/projects/{id}", project.id())
                        .header("X-Session-Token", token("bob", "pw2")))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/projects/{id}", project.id())
                        .header("X-Session-Token", token("alice", "pw1")))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("用户 B 改名 / 回滚 / 部署 / 看版本 → 全部 403")
    void otherUserCannotMutateProject() throws Exception {
        Project project = aliceProjectWithContent();
        String bob = token("bob", "pw2");

        mockMvc.perform(post("/api/projects/{id}/rename", project.id())
                        .header("X-Session-Token", bob)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"被篡改\"}"))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/projects/{id}/versions/{versionId}/activate", project.id(), "v1")
                        .header("X-Session-Token", bob))
                .andExpect(status().isForbidden());

        mockMvc.perform(post("/api/projects/{id}/deploy", project.id())
                        .header("X-Session-Token", bob))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/projects/{id}/versions", project.id())
                        .header("X-Session-Token", bob))
                .andExpect(status().isForbidden());

        // 项目内容不能被改坏
        assertThat(projectService.find(project.id()).orElseThrow().name()).isNotEqualTo("被篡改");
    }

    @Test
    @DisplayName("项目列表只含自己的项目")
    void listOnlyContainsOwnProjects() throws Exception {
        Project project = aliceProjectWithContent();

        String body = mockMvc.perform(get("/api/projects")
                        .header("X-Session-Token", token("bob", "pw2")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(project.id());
    }

    @Test
    @DisplayName("共享口令（匿名）同样拿不到登录用户的项目")
    void anonymousCannotReadUserProject() throws Exception {
        Project project = aliceProjectWithContent();

        mockMvc.perform(get("/api/projects/{id}", project.id())
                        .header("X-API-Key", "test-shared-key"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("在别人的项目上发起生成 → 403（不进 SSE、不扣额度）")
    void otherUserCannotGenerateOnProject() throws Exception {
        Project project = aliceProjectWithContent();

        mockMvc.perform(post("/api/chat/stream")
                        .header("X-Session-Token", token("bob", "pw2"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"projectId\":\"" + project.id() + "\",\"message\":\"改一下\"}"))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("不存在的项目 → 404（不泄露归属信息）")
    void unknownProjectIs404() throws Exception {
        mockMvc.perform(get("/api/projects/{id}", "p_notexist")
                        .header("X-Session-Token", token("bob", "pw2")))
                .andExpect(status().isNotFound());
    }

    @Test
    @DisplayName("公开发布页由应用自身下发 CSP / nosniff / no-referrer")
    void publishedPageCarriesSecurityHeaders() throws Exception {
        Project project = aliceProjectWithContent();
        Project deployed = projectService.deploy(project.id(), "alice");

        mockMvc.perform(get("/a/{key}", deployed.deployKey()))
                .andExpect(status().isOk())
                .andExpect(header().exists("Content-Security-Policy"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));

        String csp = mockMvc.perform(get("/a/{key}", deployed.deployKey()))
                .andReturn().getResponse().getHeader("Content-Security-Policy");
        assertThat(csp)
                .contains("default-src 'self'")
                .contains("script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:")
                .contains("connect-src 'self'")
                .contains("form-action 'self'")
                .contains("object-src 'none'")
                .contains("frame-ancestors 'self'");
    }
}
