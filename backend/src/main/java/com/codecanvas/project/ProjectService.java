package com.codecanvas.project;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

/**
 * 项目服务：创建、落版本、回滚、改名、发布。
 *
 * <p><b>归属鉴权</b>：所有"按当前登录用户"暴露的读写路径都必须先过
 * {@link #checkProjectAccess(String, String)}——项目不存在 404，存在但不属于该用户 403。
 * 控制器层禁止再直接调用 {@link #find(String)} / {@link #require(String)}（那是给
 * 编排层与公开链路用的无鉴权入口）。
 */
@Service
public class ProjectService {

    private static final Logger log = LoggerFactory.getLogger(ProjectService.class);

    /** 发布密钥字母表：去掉了容易混淆的字符（0/O、1/l/I）。 */
    private static final String KEY_ALPHABET = "23456789abcdefghjkmnpqrstuvwxyz";
    /** 发布密钥长度：32 个字符的字母表 × 16 位 ≈ 80 bit 熵。 */
    private static final int KEY_LENGTH = 16;
    /** 密钥必须用密码学安全随机源：{@code java.util.Random} 的序列可被预测。 */
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();

    private final ProjectRepository repository;

    public ProjectService(ProjectRepository repository) {
        this.repository = repository;
    }

    /**
     * 当前请求的归属标识。
     *
     * <p>登录会话返回真实用户名；共享口令（X-API-Key）模式没有身份，统一落到
     * {@link Project#ANONYMOUS_OWNER}——该模式下的所有请求共用一个命名空间。
     */
    public static String currentOwnerId() {
        String user = com.codecanvas.security.SessionAuthInterceptor.currentUser();
        return user == null || user.isBlank() ? Project.ANONYMOUS_OWNER : user;
    }

    /**
     * 项目归属校验：唯一的鉴权入口。
     *
     * @return 校验通过的项目
     * @throws ResponseStatusException 项目不存在 → 404；不属于该用户 → 403
     */
    public Project checkProjectAccess(String userId, String projectId) {
        String owner = userId == null || userId.isBlank() ? Project.ANONYMOUS_OWNER : userId;
        if (projectId == null || projectId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在");
        }
        Project project = repository.findById(projectId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.NOT_FOUND, "项目不存在"));
        if (!project.ownedBy(owner)) {
            log.warn("[authz] 拒绝越权访问：user={} project={}", owner, projectId);
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "无权访问该项目");
        }
        return project;
    }

    /** 只列出当前用户自己的项目。 */
    public List<Project> listOwned(String userId) {
        String owner = userId == null || userId.isBlank() ? Project.ANONYMOUS_OWNER : userId;
        return repository.findAllSorted().stream()
                .filter(project -> project.ownedBy(owner))
                .toList();
    }

    /** 无鉴权查找：仅供编排层内部与公开链路（发布密钥）使用，控制器禁止调用。 */
    public Optional<Project> find(String id) {
        return id == null ? Optional.empty() : repository.findById(id);
    }

    /** 无鉴权读取：仅供编排层内部使用，控制器禁止调用。 */
    public Project require(String id) {
        return repository.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("项目不存在: " + id));
    }

    /** 带鉴权的读取：编排层用它代替 {@link #require(String)}。 */
    public Project requireOwned(String projectId, String userId) {
        return checkProjectAccess(userId, projectId);
    }

    public Project create(String prompt, String ownerId) {
        String owner = ownerId == null || ownerId.isBlank() ? Project.ANONYMOUS_OWNER : ownerId;
        Project project = Project.create("p_" + shortId(), deriveName(prompt), prompt, owner);
        return repository.save(project);
    }

    /** 写入一个新版本快照，并置为当前版本。 */
    public Project saveVersion(Project project,
                               List<ProjectFile> files,
                               String summary,
                               String requirement,
                               int healAttempts,
                               double cost,
                               long inputTokens,
                               long outputTokens,
                               String model,
                               String tierLabel) {
        int index = project.versions() == null ? 0 : project.versions().size();
        VersionSnapshot snapshot = new VersionSnapshot(
                "v" + (index + 1),
                "第 " + (index + 1) + " 版",
                summary,
                requirement,
                Instant.now(),
                files,
                healAttempts,
                cost,
                inputTokens,
                outputTokens,
                model,
                tierLabel);
        return repository.save(project.withNewVersion(snapshot));
    }

    public Project updatePrd(Project project, String prd) {
        return repository.save(project.withPrd(prd));
    }

    public Project activate(String projectId, String versionId, String userId) {
        Project project = checkProjectAccess(userId, projectId);
        if (project.versionOf(versionId) == null) {
            throw new IllegalArgumentException("版本不存在: " + versionId);
        }
        return repository.save(project.withActiveVersion(versionId));
    }

    public Project rename(String projectId, String name, String userId) {
        return repository.save(checkProjectAccess(userId, projectId).withName(name));
    }

    /**
     * 发布项目，返回带部署密钥的项目。
     *
     * <p>幂等：重复发布会沿用第一次生成的密钥，只刷新发布时间。
     * 这一点很重要——密钥一变，之前发给别人的链接就全废了。
     */
    public Project deploy(String projectId, String userId) {
        Project project = checkProjectAccess(userId, projectId);
        if (project.isEmpty()) {
            throw new IllegalArgumentException("项目还没有可发布的版本，先生成一个应用");
        }
        String key = project.deployed() ? project.deployKey() : generateDeployKey();
        return repository.save(project.withDeploy(key, Instant.now()));
    }

    public Optional<Project> findByDeployKey(String deployKey) {
        return repository.findByDeployKey(deployKey);
    }

    /**
     * 作品广场：已发布的项目，最近的排在前面。
     *
     * <p>只列已发布的——没发布的是用户自己的草稿，不该出现在公开列表里。
     */
    public List<Project> gallery() {
        return repository.findAll().stream()
                .filter(Project::deployed)
                .sorted(Comparator.comparing(Project::deployedAt,
                        Comparator.nullsLast(Comparator.reverseOrder())))
                .toList();
    }

    /**
     * 生成部署密钥：16 位，去掉了容易混淆的字符（0/O、1/l/I）。
     *
     * <p>密钥用 {@link SecureRandom} 生成并做冲突重试：发布链接本身是公开的，
     * 但密钥不可预测——可预测的密钥意味着别人能枚举出你"没发布"的链接。
     * （改造前用的是 8 位 + {@code java.util.Random}，序列可由少量样本反推。）
     */
    private String generateDeployKey() {
        for (int attempt = 0; attempt < 10; attempt++) {
            StringBuilder sb = new StringBuilder(KEY_LENGTH);
            for (int i = 0; i < KEY_LENGTH; i++) {
                sb.append(KEY_ALPHABET.charAt(SECURE_RANDOM.nextInt(KEY_ALPHABET.length())));
            }
            String key = sb.toString();
            if (repository.findByDeployKey(key).isEmpty()) {
                return key;
            }
            log.warn("[deploy] 发布密钥冲突，重试第 {} 次", attempt + 1);
        }
        throw new IllegalStateException("生成发布密钥失败：连续冲突");
    }

    /** 从需求里取一个短名字当项目名。 */
    static String deriveName(String prompt) {
        if (prompt == null || prompt.isBlank()) {
            return "未命名应用";
        }
        String text = prompt.trim();
        for (String prefix : List.of("帮我做", "帮我写", "帮我生成", "帮我", "请帮我", "做一个", "做个",
                "写一个", "写个", "设计一个", "设计个", "生成一个", "生成个", "创建一个", "创建个", "我想要一个", "我想要")) {
            if (text.startsWith(prefix)) {
                text = text.substring(prefix.length());
                break;
            }
        }
        text = text.replaceAll("[。，,.！!?？\\s]+$", "").trim();
        if (text.isEmpty()) {
            text = prompt.trim();
        }
        return text.length() > 16 ? text.substring(0, 16) + "…" : text;
    }

    private String shortId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}
