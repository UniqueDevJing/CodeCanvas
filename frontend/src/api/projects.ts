import { apiGet, apiPost } from './client';
import {
  demoActivateVersion,
  demoDeployProject,
  demoFetchGallery,
  demoFetchProject,
  demoFetchProjects,
  isDemoMode,
  withDemoFallback,
} from './demo';
import type { DeployInfo, GalleryItem, ProjectDetail, ProjectSummary } from '../types';

interface ProjectListResponse {
  projects: ProjectSummary[];
}

/** GET /api/projects（演示模式 / API 不可用时返回本地 mock，并亮演示横幅） */
export async function fetchProjects(): Promise<ProjectSummary[]> {
  return withDemoFallback(
    async () => (await apiGet<ProjectListResponse>('/projects')).projects ?? [],
    demoFetchProjects,
  );
}

/** GET /api/projects/{id} */
export function fetchProject(projectId: string): Promise<ProjectDetail> {
  return withDemoFallback(
    () => apiGet<ProjectDetail>(`/projects/${encodeURIComponent(projectId)}`),
    () => demoFetchProject(projectId),
  );
}

/** POST /api/projects/{id}/versions/{versionId}/activate —— 回滚到指定版本 */
export function activateVersion(projectId: string, versionId: string): Promise<ProjectDetail> {
  return withDemoFallback(
    () =>
      apiPost<ProjectDetail>(
        `/projects/${encodeURIComponent(projectId)}/versions/${encodeURIComponent(versionId)}/activate`,
      ),
    () => demoActivateVersion(projectId, versionId),
  );
}

/**
 * POST /api/projects/{id}/deploy —— 发布项目，拿到公开访问的部署密钥。
 * 幂等：重复调用返回同一个密钥，已分享出去的链接不会失效。
 * 演示模式下只是本地模拟发布，链接带 #demo/ 前缀，不会真的对外提供服务。
 */
export function deployProject(projectId: string): Promise<DeployInfo> {
  return withDemoFallback(
    () => apiPost<DeployInfo>(`/projects/${encodeURIComponent(projectId)}/deploy`),
    () => demoDeployProject(projectId),
  );
}

/**
 * GET /api/gallery —— 作品广场：所有已发布的作品。
 * 是公开接口，不需要登录。
 */
export async function fetchGallery(): Promise<GalleryItem[]> {
  return withDemoFallback(
    async () => (await apiGet<{ items: GalleryItem[] }>('/gallery')).items ?? [],
    demoFetchGallery,
  );
}

/**
 * 由部署密钥推出公开访问地址。
 *
 * 不用后端返回的绝对地址：后端不知道自己被部署在哪个域名/子路径下，
 * 用当前页面的 origin + 当前部署前缀推导出来的链接才是永远正确的
 * （换成域名、加 HTTPS、改前缀都自动跟随）。
 * 演示模式没有后端托管 /a/{key}，链接指向演示页本身并带 #demo/ 标识，不冒充真实发布。
 */
export function buildShareUrl(deployKey: string): string {
  const base = import.meta.env.BASE_URL || '/';
  if (isDemoMode()) return `${window.location.origin}${base}#demo/${deployKey}`;
  return `${window.location.origin}${base}a/${deployKey}`;
}
