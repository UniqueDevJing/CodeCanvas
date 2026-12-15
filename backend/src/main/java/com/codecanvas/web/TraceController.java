package com.codecanvas.web;

import com.codecanvas.agent.trace.RunDiff;
import com.codecanvas.agent.trace.RunTrace;
import com.codecanvas.agent.trace.RunTraceStore;
import com.codecanvas.agent.trace.RunTraceSummary;
import com.codecanvas.project.ProjectService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.Map;

/**
 * 执行轨迹查询端点（C3 时间旅行）。
 *
 * <p>回放在前端完成：轨迹 JSON 里的每个事件都带 elapsedMs（相对运行起点的毫秒数），
 * 前端按时间轴动画重演即可，无需再开一条 SSE。diff 由后端做——
 * 汇总指标与分阶段耗时的对齐逻辑只写一份。
 *
 * <p><b>归属鉴权</b>：轨迹里带 {@code projectId} 与用户原始需求文本，
 * 必须和项目一样按当前登录用户过滤，否则等于绕开项目鉴权直接读别人的需求。
 */
@RestController
@RequestMapping("/api/traces")
public class TraceController {

    /** 过滤前要多取一些，否则「最近 N 条」里别人的记录会把本人的挤掉。 */
    private static final int SCAN_WINDOW = 2000;

    private final RunTraceStore store;
    private final ProjectService projects;

    public TraceController(RunTraceStore store, ProjectService projects) {
        this.store = store;
        this.projects = projects;
    }

    /** 最近 N 次运行摘要（默认 50，不含事件明细），只含本人项目 */
    @GetMapping
    public List<RunTraceSummary> list(@RequestParam(defaultValue = "50") int limit) {
        String owner = ProjectService.currentOwnerId();
        return store.list(SCAN_WINDOW).stream()
                .filter(summary -> owned(owner, summary.projectId()))
                .limit(Math.max(1, limit))
                .toList();
    }

    /** 可回放运行数（验收指标），只统计本人项目 */
    @GetMapping("/stats")
    public Map<String, Object> stats() {
        String owner = ProjectService.currentOwnerId();
        long replayable = store.list(SCAN_WINDOW).stream()
                .filter(summary -> owned(owner, summary.projectId()))
                .filter(summary -> summary.eventCount() > 0)
                .count();
        return Map.of("replayableRuns", replayable);
    }

    /** diff 两次运行（注意：字面路径优先于 /{runId} 匹配） */
    @GetMapping("/diff")
    public RunDiff diff(@RequestParam String from, @RequestParam String to) {
        requireOwned(from);
        requireOwned(to);
        RunDiff diff = store.diff(from, to);
        if (diff == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "运行不存在");
        }
        return diff;
    }

    /** 单次运行的完整轨迹（回放数据源，含事件明细） */
    @GetMapping("/{runId}")
    public RunTrace get(@PathVariable String runId) {
        return requireOwned(runId);
    }

    private RunTrace requireOwned(String runId) {
        RunTrace trace = store.get(runId);
        if (trace == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "运行不存在");
        }
        projects.checkProjectAccess(ProjectService.currentOwnerId(), trace.projectId());
        return trace;
    }

    /** 项目已删除或不属于本人时都视为不可见，避免通过报错差异探测他人项目是否存在。 */
    private boolean owned(String owner, String projectId) {
        try {
            projects.checkProjectAccess(owner, projectId);
            return true;
        } catch (ResponseStatusException denied) {
            return false;
        }
    }
}
