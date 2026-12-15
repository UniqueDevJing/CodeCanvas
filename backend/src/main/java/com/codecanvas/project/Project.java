package com.codecanvas.project;

import com.fasterxml.jackson.annotation.JsonIgnore;
import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 一个生成项目。
 *
 * <p>用 record + with 方法而非可变对象：每次迭代产出新实例，避免并发下共享状态被改坏。
 *
 * <p>ignoreUnknown：落盘的是整个 record 的 JSON，应用升级后新增字段写的文件要能被旧版本读，
 * 旧字段写的文件也要能被新版本读——否则一次升级就会让启动时的 loadAll 静默丢掉全部历史项目。
 *
 * @param prompt           用户第一句话说的需求
 * @param prd              结构化需求文档，多轮迭代时的稳定上下文
 * @param currentVersionId 当前生效的版本
 * @param ownerId          项目归属者（登录用户名；共享口令模式为 {@link #ANONYMOUS_OWNER}）。
 *                         历史项目可能为 null，由 {@code FileSystemProjectRepository} 在启动时回填。
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record Project(
        String id,
        String name,
        String prompt,
        String prd,
        Instant createdAt,
        Instant updatedAt,
        List<ProjectFile> files,
        List<VersionSnapshot> versions,
        String currentVersionId,
        String deployKey,
        Instant deployedAt,
        String ownerId) {

    /**
     * 共享口令（X-API-Key）模式下的归属标识。
     *
     * <p>该模式下请求没有真实身份，所有此类请求共用这一个命名空间——等价于改造前的行为。
     * 登录用户名不得与它相同（{@code UserAuthService} 会拒绝），否则会越权拿到匿名项目。
     */
    public static final String ANONYMOUS_OWNER = "anonymous";

    public static Project create(String id, String name, String prompt) {
        return create(id, name, prompt, null);
    }

    public static Project create(String id, String name, String prompt, String ownerId) {
        Instant now = Instant.now();
        return new Project(id, name, prompt, "", now, now,
                List.of(), new ArrayList<>(), null, null, null, ownerId);
    }

    /** 变更归属者（仅用于存量项目回填与迁移）。 */
    public Project withOwner(String newOwnerId) {
        return new Project(id, name, prompt, prd, createdAt, updatedAt, files, versions,
                currentVersionId, deployKey, deployedAt, newOwnerId);
    }

    public Project withPrd(String newPrd) {
        return new Project(id, name, prompt, newPrd, createdAt, Instant.now(), files, versions,
                currentVersionId, deployKey, deployedAt, ownerId);
    }

    public Project withName(String newName) {
        return new Project(id, newName, prompt, prd, createdAt, Instant.now(), files, versions,
                currentVersionId, deployKey, deployedAt, ownerId);
    }

    /**
     * 发布：记录部署密钥与时间。
     *
     * <p>密钥只在首次发布时生成，之后保持不变——已分享出去的链接不能因为再点一次发布就失效。
     */
    public Project withDeploy(String key, Instant at) {
        return new Project(id, name, prompt, prd, createdAt, Instant.now(), files, versions,
                currentVersionId, key, at, ownerId);
    }

    /** 追加一个新版本并置为当前版本。 */
    public Project withNewVersion(VersionSnapshot snapshot) {
        List<VersionSnapshot> next = new ArrayList<>(versions);
        next.add(snapshot);
        return new Project(id, name, prompt, prd, createdAt, Instant.now(),
                snapshot.files(), next, snapshot.id(), deployKey, deployedAt, ownerId);
    }

    /** 切换到指定版本（回滚）。 */
    public Project withActiveVersion(String versionId) {
        VersionSnapshot target = versionOf(versionId);
        if (target == null) {
            return this;
        }
        return new Project(id, name, prompt, prd, createdAt, Instant.now(),
                target.files(), versions, versionId, deployKey, deployedAt, ownerId);
    }

    /**
     * 归属判定（fail-closed）。
     *
     * <p>ownerId 为空的历史项目一律视为"不属于任何人"——回填逻辑负责在启动时补齐，
     * 在补齐之前宁可拒绝访问，也不把无主项目放给任意登录用户。
     */
    public boolean ownedBy(String userId) {
        return ownerId != null && !ownerId.isBlank() && userId != null && ownerId.equals(userId);
    }

    public boolean deployed() {
        return deployKey != null && !deployKey.isBlank();
    }

    public VersionSnapshot versionOf(String versionId) {
        if (versions == null) {
            return null;
        }
        return versions.stream().filter(v -> v.id().equals(versionId)).findFirst().orElse(null);
    }

    public VersionSnapshot currentVersion() {
        return currentVersionId == null ? null : versionOf(currentVersionId);
    }

    public String mainFileContent() {
        return files == null || files.isEmpty() || files.get(0) == null
                ? "" : files.get(0).content();
    }

    @JsonIgnore   // 否则 Jackson 按 isX() 约定把 "empty" 写进项目 JSON（实测已发生）
    public boolean isEmpty() {
        return files == null || files.isEmpty();
    }
}
