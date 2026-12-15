package com.codecanvas.web;

import com.codecanvas.project.Project;
import com.codecanvas.project.ProjectService;
import com.codecanvas.project.VersionSnapshot;
import com.codecanvas.web.dto.ProjectDtos;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 发布与公开访问。
 *
 * <p>「发布」把项目变成一个固定链接，任何人拿到链接就能打开——打开看到的是<b>应用本身</b>，
 * 而不是平台界面。这是"做出来的东西能被别人看到"的关键一步。
 *
 * <p>两个刻意的设计：
 * <ol>
 *   <li><b>密钥幂等</b>：重复发布沿用同一个密钥，避免把已经发出去的链接作废</li>
 *   <li><b>发布的永远是当前版本</b>：改了需求重新发布，链接不变、内容更新</li>
 * </ol>
 */
@RestController
public class DeployController {

    private static final String CSP_HEADER = "Content-Security-Policy";

    /**
     * 发布页 CSP：<b>由应用自己下发</b>，不依赖 nginx（此前只有 deploy/remote-setup.sh 里的
     * nginx location 在加，应用自身一个头都不发——nginx 前面没有网关时就是裸奔）。
     *
     * <p>说明：这是纵深防御，不是隔离边界。同源发布页要真正隔离，必须换独立域名承载。
     */
    private static final String PUBLISHED_APP_CSP =
            "default-src 'self'; "
                    + "script-src 'self' 'unsafe-inline' 'unsafe-eval' blob:; "
                    + "connect-src 'self'; "
                    + "form-action 'self'; "
                    + "object-src 'none'; "
                    + "frame-ancestors 'self'";

    private final ProjectService projectService;

    public DeployController(ProjectService projectService) {
        this.projectService = projectService;
    }

    /** 发布项目（幂等）。只有项目归属者可以发布。 */
    @PostMapping("/api/projects/{id}/deploy")
    public ResponseEntity<ProjectDtos.DeployInfo> deploy(@PathVariable String id) {
        try {
            Project project = projectService.deploy(id, ProjectService.currentOwnerId());
            return ResponseEntity.ok(new ProjectDtos.DeployInfo(
                    project.id(), project.deployed(), project.deployKey(), project.deployedAt()));
        } catch (IllegalArgumentException e) {
            return ResponseEntity.badRequest().build();
        }
    }

    /**
     * 作品广场：所有已发布作品。
     *
     * <p>不返回文件内容（可能很大），只给列表展示需要的字段；点进去看详情直接走发布地址。
     */
    @GetMapping("/api/gallery")
    public ProjectDtos.GalleryResponse gallery() {
        List<ProjectDtos.GalleryItem> items = projectService.gallery().stream()
                .map(project -> new ProjectDtos.GalleryItem(
                        project.id(),
                        project.name(),
                        project.prompt(),
                        project.deployKey(),
                        latestSummary(project),
                        project.deployedAt(),
                        project.updatedAt()))
                .toList();
        return new ProjectDtos.GalleryResponse(items);
    }

    private String latestSummary(Project project) {
        List<VersionSnapshot> versions = project.versions();
        if (versions == null || versions.isEmpty()) {
            return "";
        }
        String summary = versions.get(versions.size() - 1).summary();
        return summary == null ? "" : summary;
    }

    /**
     * 公开发布页：直接返回生成的应用本体。
     *
     * <p>不带平台外壳、不需要登录。路径短（/a/{key}）是为了让链接好记好发。
     *
     * <p><b>⚠️ 这里返回的是模型生成的 HTML，且与平台同源</b>。真正的隔离必须靠独立域名
     * （例如把发布页挂到 {@code *.app.example.com}，与平台站点不共享 Cookie/存储），
     * 下面的 CSP 只是纵深防御，不是隔离边界：同源意味着生成的脚本理论上仍能读到
     * 平台同源下的资源（例如前端 bundle 里的 VITE_API_KEY）。
     * 因此这里至少做到：不让它把平台当成免费令牌池（{@code form-action}/{@code connect-src}
     * 限死在自身）、不让它被嵌到第三方页面里（{@code frame-ancestors 'self'}）、
     * 不让它被当成别的类型解析（{@code nosniff}）、不外泄引用来源（{@code no-referrer}）。
     */
    @GetMapping(value = "/a/{key}", produces = "text/html;charset=UTF-8")
    public ResponseEntity<String> publicApp(@PathVariable String key) {
        return projectService.findByDeployKey(key)
                .filter(project -> !project.isEmpty())
                .map(project -> ResponseEntity.ok()
                        // 应用可能被反复迭代，不能让浏览器或 CDN 缓存住旧版本
                        .cacheControl(CacheControl.noStore())
                        .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                        .header(CSP_HEADER, PUBLISHED_APP_CSP)
                        .header("X-Content-Type-Options", "nosniff")
                        .header("Referrer-Policy", "no-referrer")
                        // C3：发布页同样走内联装配，多文件项目的相对引用在公开链接下也能加载
                        .body(com.codecanvas.common.PreviewAssembler.assemble(
                                "index.html", project.files())))
                .orElseGet(() -> ResponseEntity.status(404)
                        .contentType(new MediaType(MediaType.TEXT_HTML, StandardCharsets.UTF_8))
                        .header(CSP_HEADER, PUBLISHED_APP_CSP)
                        .header("X-Content-Type-Options", "nosniff")
                        .header("Referrer-Policy", "no-referrer")
                        .body(notFoundPage()));
    }

    private String notFoundPage() {
        return """
                <!DOCTYPE html>
                <html lang="zh-CN">
                <head>
                <meta charset="UTF-8">
                <meta name="viewport" content="width=device-width, initial-scale=1.0">
                <title>页面不存在</title>
                <style>
                  body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;
                    background:#f6f6f4;color:#1a1a18;
                    font-family:-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang SC","Microsoft YaHei",sans-serif}
                  .box{text-align:center;padding:40px}
                  h1{font-size:20px;font-weight:600;margin:0 0 8px}
                  p{color:#8a8a85;margin:0;font-size:14px}
                </style>
                </head>
                <body>
                  <div class="box">
                    <h1>这个应用不存在或已被删除</h1>
                    <p>请确认链接是否完整。</p>
                  </div>
                </body>
                </html>
                """;
    }
}
