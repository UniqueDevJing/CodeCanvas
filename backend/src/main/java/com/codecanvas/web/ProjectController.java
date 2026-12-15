package com.codecanvas.web;

import com.codecanvas.project.Project;
import com.codecanvas.project.ProjectService;
import com.codecanvas.project.VersionSnapshot;
import com.codecanvas.sandbox.SandboxExecutorResolver;
import com.codecanvas.sandbox.SandboxedPreview;
import com.codecanvas.web.dto.ProjectDtos;
import java.util.List;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 项目与版本管理。
 *
 * <p><b>归属鉴权</b>：本控制器的每一条路径都按当前登录用户过滤，鉴权统一走
 * {@link ProjectService#checkProjectAccess(String, String)}（不存在 404 / 非本人 403）。
 * 禁止在这里直接调用无鉴权的 {@code find}/{@code require}。
 */
@RestController
@RequestMapping("/api/projects")
public class ProjectController {

    private final ProjectService projectService;
    private final SandboxExecutorResolver sandbox;

    public ProjectController(ProjectService projectService, SandboxExecutorResolver sandbox) {
        this.projectService = projectService;
        this.sandbox = sandbox;
    }

    @GetMapping
    public ProjectDtos.ProjectList list() {
        List<ProjectDtos.ProjectSummary> items = projectService.listOwned(ProjectService.currentOwnerId())
                .stream()
                .map(ProjectDtos.ProjectSummary::of)
                .toList();
        return new ProjectDtos.ProjectList(items);
    }

    @GetMapping("/{id}")
    public ResponseEntity<ProjectDtos.ProjectDetail> detail(@PathVariable String id) {
        Project project = projectService.checkProjectAccess(ProjectService.currentOwnerId(), id);
        return ResponseEntity.ok(toDetail(project));
    }

    /** 版本回滚。 */
    @PostMapping("/{id}/versions/{versionId}/activate")
    public ResponseEntity<ProjectDtos.ProjectDetail> activate(@PathVariable String id,
                                                              @PathVariable String versionId) {
        Project project = projectService.activate(id, versionId, ProjectService.currentOwnerId());
        return ResponseEntity.ok(toDetail(project));
    }

    @PostMapping("/{id}/rename")
    public ResponseEntity<ProjectDtos.ProjectDetail> rename(@PathVariable String id,
                                                            @RequestBody ProjectDtos.RenameRequest request) {
        if (request == null || request.name() == null || request.name().isBlank()) {
            return ResponseEntity.badRequest().build();
        }
        Project project = projectService.rename(id, request.name().trim(), ProjectService.currentOwnerId());
        return ResponseEntity.ok(toDetail(project));
    }

    private ProjectDtos.ProjectDetail toDetail(Project project) {
        List<ProjectDtos.VersionItem> versions = project.versions() == null ? List.of()
                : project.versions().stream()
                .map(snapshot -> ProjectDtos.VersionItem.of(snapshot, project.currentVersionId()))
                .toList();
        SandboxedPreview preview = project.isEmpty()
                ? new SandboxedPreview("", sandbox.id(), "")
                // C3：多文件项目预览先内联相对引用，再进沙箱
                : sandbox.prepare(previewSource(project), project.id(), project.currentVersionId());
        return new ProjectDtos.ProjectDetail(
                project.id(),
                project.name(),
                project.prompt(),
                project.prd(),
                project.files(),
                versions,
                preview.html(),
                project.deployed(),
                project.deployKey(),
                project.deployedAt());
    }

    /** C3：预览源 = 入口文件 + 项目内相对引用内联；单文件项目行为不变。 */
    private String previewSource(Project project) {
        return com.codecanvas.common.PreviewAssembler.assemble(
                "index.html", project.files());
    }

    @GetMapping("/{id}/versions")
    public ResponseEntity<List<ProjectDtos.VersionItem>> versions(@PathVariable String id) {
        Project project = projectService.checkProjectAccess(ProjectService.currentOwnerId(), id);
        List<VersionSnapshot> snapshots = project.versions() == null ? List.of() : project.versions();
        return ResponseEntity.ok(snapshots.stream()
                .map(snapshot -> ProjectDtos.VersionItem.of(snapshot, project.currentVersionId()))
                .toList());
    }
}
