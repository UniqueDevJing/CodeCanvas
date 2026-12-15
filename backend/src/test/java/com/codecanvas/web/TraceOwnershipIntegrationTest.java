package com.codecanvas.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.codecanvas.agent.AgentListener;
import com.codecanvas.agent.trace.RunTrace;
import com.codecanvas.agent.trace.RunTraceRecorder;
import com.codecanvas.agent.trace.RunTraceStore;
import com.codecanvas.project.Project;
import com.codecanvas.project.ProjectService;
import com.codecanvas.security.UserAuthService;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 轨迹端点的归属鉴权。
 *
 * <p>轨迹里带 {@code projectId} 与用户原始需求文本，改造前 {@code /api/traces*} 完全不过滤，
 * 等于绕开项目鉴权直接读别人的需求——这里把越权钉成 403。
 */
@SpringBootTest
@AutoConfigureMockMvc
@TestPropertySource(properties = {
        "codecanvas.storage.dir=target/test-data-trace-ownership",
        "codecanvas.llm.mode=mock",
        "codecanvas.auth.users=alice:pw1,bob:pw2",
        "codecanvas.api.key=test-shared-key",
        "spring.ai.mcp.server.enabled=false"
})
class TraceOwnershipIntegrationTest {

    private static final AgentListener NOOP = AgentListener.noop();

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private UserAuthService userAuth;

    @Autowired
    private ProjectService projectService;

    @Autowired
    private RunTraceStore traceStore;

    private String token(String username, String password) {
        return userAuth.login(username, password).orElseThrow();
    }

    /** 给 alice 的项目造一条轨迹，返回 runId。 */
    private String aliceTrace() {
        Project project = projectService.create("alice 的私密需求", "alice");
        String runId = RunTrace.newId();
        RunTraceRecorder recorder = new RunTraceRecorder(runId, NOOP);
        recorder.begin("INITIAL", "PIPELINE", "alice 的私密需求");
        recorder.onSession(project.id(), true);
        traceStore.save(recorder.runningSnapshot());
        return runId;
    }

    @Test
    @DisplayName("用户 B 读取用户 A 的轨迹 → 403；A 自己读取 → 200")
    void otherUserCannotReadTrace() throws Exception {
        String runId = aliceTrace();

        mockMvc.perform(get("/api/traces/{runId}", runId)
                        .header("X-Session-Token", token("bob", "pw2")))
                .andExpect(status().isForbidden());

        mockMvc.perform(get("/api/traces/{runId}", runId)
                        .header("X-Session-Token", token("alice", "pw1")))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("轨迹列表只含自己的运行")
    void listOnlyContainsOwnTraces() throws Exception {
        String runId = aliceTrace();

        String body = mockMvc.perform(get("/api/traces")
                        .header("X-Session-Token", token("bob", "pw2")))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();

        assertThat(body).doesNotContain(runId);
    }

    @Test
    @DisplayName("diff 两次他人的运行 → 403")
    void otherUserCannotDiffTraces() throws Exception {
        String runId = aliceTrace();

        mockMvc.perform(get("/api/traces/diff").param("from", runId).param("to", runId)
                        .header("X-Session-Token", token("bob", "pw2")))
                .andExpect(status().isForbidden());
    }

    @Test
    @DisplayName("不存在的运行 → 404")
    void unknownRunIsNotFound() throws Exception {
        mockMvc.perform(get("/api/traces/{runId}", "no-such-run")
                        .header("X-Session-Token", token("alice", "pw1")))
                .andExpect(status().isNotFound());
    }
}
