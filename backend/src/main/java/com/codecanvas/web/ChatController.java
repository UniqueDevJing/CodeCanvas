package com.codecanvas.web;

import com.codecanvas.agent.AgentOrchestrator;
import com.codecanvas.agent.AgentRunRequest;
import com.codecanvas.project.ProjectRunLock;
import com.codecanvas.project.ProjectService;
import com.codecanvas.web.dto.ChatRequestDto;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.concurrent.ExecutorService;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/**
 * 生成入口。
 *
 * <p>只有一个流式端点，同时承担两种触发：用户提需求、以及前端沙箱捕获到运行时报错后的自动修复。
 * 合成一个端点的好处是编排逻辑只有一份，且"自动修复"在界面上和一次普通迭代长得一样，用户能看懂。
 */
@RestController
@RequestMapping("/api/chat")
public class ChatController {

    /** 单次生成最长等待时间（含多轮修复），给足冗余。 */
    private static final long TIMEOUT_MILLIS = 15 * 60 * 1000L;

    private final AgentOrchestrator orchestrator;
    private final ExecutorService agentExecutor;
    private final ObjectMapper objectMapper;
    private final ProjectRunLock runLock;
    /** 项目归属鉴权（越权直接 403，不进 SSE） */
    private final ProjectService projectService;
    /** 每日生成额度（成本护栏） */
    private final DailyQuota dailyQuota;
    /** C7：登录用户的独立配额与成本上限 */
    private final UserQuota userQuota;

    public ChatController(AgentOrchestrator orchestrator,
                          ProjectRunLock runLock,
                          ProjectService projectService,
                          DailyQuota dailyQuota,
                          UserQuota userQuota,
                          @Qualifier("agentExecutor") ExecutorService agentExecutor,
                          ObjectMapper objectMapper) {
        this.orchestrator = orchestrator;
        this.runLock = runLock;
        this.projectService = projectService;
        this.dailyQuota = dailyQuota;
        this.userQuota = userQuota;
        this.agentExecutor = agentExecutor;
        this.objectMapper = objectMapper;
    }

    @PostMapping(value = "/stream", produces = "text/event-stream;charset=UTF-8")
    public SseEmitter stream(@RequestHeader(value = "X-Session-Token", required = false) String sessionToken,
                             @RequestBody ChatRequestDto request) {
        // 归属鉴权放在最前面：越权请求既不该扣额度，也不该占项目锁。
        // 鉴权失败直接抛 403/404（HTTP 层），而不是先建 SSE 再在流里报错。
        String ownerId = ProjectService.currentOwnerId();
        AgentRunRequest agentRequest = request.toAgentRequest().withOwner(ownerId);
        if (agentRequest.projectId() != null && !agentRequest.projectId().isBlank()) {
            projectService.checkProjectAccess(ownerId, agentRequest.projectId());
        }
        // 同一项目不允许并发生成：两个人格同时改写一个页面，结果不可解释也不可复现。
        // 存储层已能保证不丢版本，但产品语义上应当直接拒绝（409），让用户等前一次结束。
        // 先扣额度再占锁：额度是成本护栏，必须在真正开始生成前生效。
        // 顺序关键——先占锁再扣额度会让"被额度拒绝"的请求仍占着锁，后续请求全变 409。
        if (!dailyQuota.tryAcquire()) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS,
                    "今日生成额度已用尽（上限 " + dailyQuota.limit() + " 次/天），请明天再试或联系管理员");
        }
        // C7：登录用户按身份独立计数；共享口令匿名访问仍只受全局额度管控
        String username = com.codecanvas.security.SessionAuthInterceptor.currentUser();
        String userRejectReason = username == null ? null : userQuota.tryAcquire(username);
        if (userRejectReason != null) {
            throw new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, userRejectReason);
        }
        if (!runLock.tryAcquire(agentRequest.projectId())) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,
                    "该项目正在生成中，请等待当前生成结束（同一项目不支持并发生成）");
        }
        SseEmitter emitter = new SseEmitter(TIMEOUT_MILLIS);
        SseAgentListener listener = new SseAgentListener(emitter, objectMapper,
                cost -> userQuota.recordCost(username, cost));

        emitter.onTimeout(() -> listener.abort("生成超时"));
        emitter.onError(error -> listener.abort("连接异常：" + error.getMessage()));

        // 断连探测：Spring 不会稳定回调 onError/onCompletion，必须靠心跳写入失败来判定。
        // 写失败 → listener.abort() → 编排层在下一个阶段边界停下（不再继续烧 token）。
        SseHeartbeat heartbeat = new SseHeartbeat(emitter, () -> listener.abort("客户端已断开"));
        heartbeat.start();

        // 放到专用线程池执行：一次生成要多次调用模型并长时间阻塞等待，不能占用 Web 请求线程
        agentExecutor.submit(() -> {
            try {
                orchestrator.run(agentRequest, listener);
            } catch (AgentOrchestrator.CancelledException cancelled) {
                // 用户已关闭页面：安静收尾，不推错误事件、不打错误日志
            } catch (Exception e) {
                listener.onError(e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage());
            } finally {
                heartbeat.stop();
                listener.done();
                runLock.release(agentRequest.projectId());
                // 生成被取消（用户关页面）时退还额度：没有产出就不该占用当日次数
                if (listener.isCancelled()) {
                    dailyQuota.refund();
                    if (username != null) {
                        userQuota.refund(username);
                    }
                }
            }
        });
        return emitter;
    }
}
