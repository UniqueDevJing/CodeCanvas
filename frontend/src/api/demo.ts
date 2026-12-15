/**
 * 演示降级数据层（GitHub Pages 静态演示 / API 不可用时）。
 *
 * 诚实边界：这里的数据全部是浏览器本地 mock，不连接真实后端、不调用真实模型、
 * 不落盘到服务器。界面通过 isDemoMode()/subscribeDemoMode() 显示「演示模式」横幅，
 * 生成结果、用量、轨迹里也显式标注演示，避免把 mock 伪装成真实后端结果。
 *
 * 启用方式：
 * 1. 构建期 VITE_DEMO_MODE=true（Pages workflow 注入）——直接演示，不发 API 请求；
 * 2. 运行时 API 不可用（网络错误 / 静态托管返回 404·405·501）——自动降级并亮横幅。
 * 鉴权失败（401/403）、限流（429）等「后端在、但拒绝」的响应不降级，原样报错。
 */
import type {
  ChatStreamRequest,
  DeployInfo,
  GalleryItem,
  ParsedStreamEvent,
  ProjectDetail,
  ProjectSummary,
  UsageLedger,
} from '../types';
import type { RunDiff, RunTrace, RunTraceSummary } from './trace';

const BUILD_DEMO = (import.meta.env.VITE_DEMO_MODE as string | undefined) === 'true';

let demoActive = BUILD_DEMO;
let demoReason = BUILD_DEMO ? '静态演示构建（未连接后端）' : '';
const listeners = new Set<() => void>();

export function isDemoMode(): boolean {
  return demoActive;
}

export function demoModeReason(): string {
  return demoReason;
}

export function subscribeDemoMode(listener: () => void): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}

export function activateDemoMode(reason: string): void {
  if (demoActive) return;
  demoActive = true;
  demoReason = reason;
  listeners.forEach((listener) => listener());
}

/** 只有「后端不存在/不可达」才降级；后端明确拒绝（401/403/429/5xx 业务错误）不降级。 */
export function shouldFallbackToDemo(error: unknown): boolean {
  if (typeof error === 'object' && error !== null) {
    const name = (error as { name?: string }).name;
    if (name === 'AbortError') return false;
    const status = (error as { status?: number }).status;
    if (typeof status === 'number') return status === 404 || status === 405 || status === 501;
  }
  // fetch 网络层失败抛 TypeError（连接拒绝 / DNS / CORS 拦截）
  return error instanceof TypeError;
}

/** 演示构建直接走 mock；否则先走真实 API，不可用时降级并亮横幅。 */
export async function withDemoFallback<T>(real: () => Promise<T>, demo: () => T): Promise<T> {
  if (isDemoMode()) return demo();
  try {
    return await real();
  } catch (error) {
    if (!shouldFallbackToDemo(error)) throw error;
    activateDemoMode('API 不可用，已切换到离线演示数据');
    return demo();
  }
}

/* ------------------------------- 本地 mock 数据 ------------------------------ */

interface DemoProject extends ProjectDetail {
  updatedAt: string;
}

function escapeHtml(text: string): string {
  return text
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;');
}

function demoPreviewHtml(title: string, prompt: string): string {
  const safeTitle = escapeHtml(title);
  const safePrompt = escapeHtml(prompt);
  return `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>${safeTitle}（演示）</title>
<style>body{font-family:system-ui,sans-serif;margin:0;min-height:100vh;display:grid;place-items:center;background:linear-gradient(135deg,#eef2ff,#fdf4ff);color:#1e293b}
.card{background:#fff;border-radius:20px;padding:36px;max-width:520px;margin:24px;box-shadow:0 20px 50px rgba(91,70,242,.18)}
.badge{display:inline-block;background:#fef3c7;color:#92400e;border-radius:999px;padding:4px 12px;font-size:13px;font-weight:600}
h1{margin:16px 0 8px;font-size:28px}p{line-height:1.7;color:#475569}
button{background:#5b46f2;color:#fff;border:0;border-radius:12px;padding:12px 22px;font-size:16px;cursor:pointer}
#count{font-size:44px;font-weight:800;margin:18px 0}</style></head>
<body><main class="card"><span class="badge">演示模式 · 本地 mock 预览</span>
<h1>${safeTitle}</h1><p>需求：${safePrompt}</p>
<p>这是 GitHub Pages 静态演示在浏览器本地生成的示例页面，未调用真实模型与后端。完整生成、自检修复与发布能力请自托管后端后体验。</p>
<div id="count">0</div><button onclick="window.__n=(window.__n||0)+1;document.getElementById('count').textContent=window.__n">点我试试</button>
</main></body></html>`;
}

function seedProject(id: string, name: string, prompt: string, deployed: boolean): DemoProject {
  const html = demoPreviewHtml(name, prompt);
  const now = new Date().toISOString();
  return {
    id,
    name,
    prompt,
    files: [{ path: 'index.html', content: html }],
    versions: [
      {
        id: `${id}-v1`,
        label: 'v1（演示）',
        createdAt: now,
        summary: '演示模式本地示例版本',
        active: true,
        healAttempts: 0,
        cost: 0,
        model: '演示模式（离线 mock）',
        tierLabel: '演示',
      },
    ],
    previewHtml: html,
    deployed,
    deployKey: deployed ? `demo-${id}` : null,
    deployedAt: deployed ? now : null,
    updatedAt: now,
  };
}

const projects = new Map<string, DemoProject>([
  ['demo-pomodoro', seedProject('demo-pomodoro', '番茄钟（演示）', '做一个番茄钟计时页面', true)],
  ['demo-todo', seedProject('demo-todo', '待办清单（演示）', '做一个待办清单应用', false)],
]);

let seq = 0;
function nextId(prefix: string): string {
  seq += 1;
  return `${prefix}-${Date.now().toString(36)}-${seq}`;
}

function toDetail(project: DemoProject): ProjectDetail {
  const { updatedAt: _updatedAt, ...detail } = project;
  return structuredClone(detail);
}

export function demoFetchProjects(): ProjectSummary[] {
  return [...projects.values()].map((p) => ({
    id: p.id,
    name: p.name,
    updatedAt: p.updatedAt,
    versionCount: p.versions.length,
    deployed: p.deployed,
  }));
}

export function demoFetchProject(projectId: string): ProjectDetail {
  const project = projects.get(projectId);
  if (!project) throw new Error('演示模式：本地没有这个项目');
  return toDetail(project);
}

export function demoActivateVersion(projectId: string, versionId: string): ProjectDetail {
  const project = projects.get(projectId);
  if (!project) throw new Error('演示模式：本地没有这个项目');
  project.versions = project.versions.map((v) => ({ ...v, active: v.id === versionId }));
  const active = project.versions.find((v) => v.id === versionId);
  if (active) {
    // 演示数据每版预览按版本标签重建，保证回滚在界面上可见变化
    project.previewHtml = demoPreviewHtml(project.name, `${project.prompt} · ${active.label}`);
    project.files = [{ path: 'index.html', content: project.previewHtml }];
  }
  project.updatedAt = new Date().toISOString();
  return toDetail(project);
}

export function demoDeployProject(projectId: string): DeployInfo {
  const project = projects.get(projectId);
  if (!project) throw new Error('演示模式：本地没有这个项目');
  if (!project.deployKey) project.deployKey = `demo-${projectId}`;
  project.deployed = true;
  project.deployedAt = project.deployedAt ?? new Date().toISOString();
  return {
    projectId,
    deployed: true,
    deployKey: project.deployKey,
    deployedAt: project.deployedAt,
  };
}

export function demoFetchGallery(): GalleryItem[] {
  return [...projects.values()]
    .filter((p) => p.deployed && p.deployKey)
    .map((p) => ({
      id: p.id,
      name: p.name,
      prompt: p.prompt,
      deployKey: p.deployKey as string,
      summary: '演示模式本地示例作品（未真实发布）',
      deployedAt: p.deployedAt ?? p.updatedAt,
      updatedAt: p.updatedAt,
    }));
}

export function demoFetchUsage(): UsageLedger {
  return {
    calls: 0,
    inputTokens: 0,
    outputTokens: 0,
    cost: 0,
    baselineCost: 0,
    savedCost: 0,
    savedPercent: 0,
    tiers: [],
    pricing: {
      flagshipInput: 0,
      flagshipOutput: 0,
      standardInput: 0,
      standardOutput: 0,
      lightInput: 0,
      lightOutput: 0,
      baselineInput: 0,
      baselineOutput: 0,
    },
    baselineNote: '演示模式：未调用真实模型，无真实用量',
    assumption: '演示模式本地 mock 数据，不代表真实成本台账',
  };
}

export function demoFetchTraces(): RunTraceSummary[] {
  return [];
}

export function demoFetchTrace(runId: string): RunTrace {
  throw new Error(`演示模式：没有运行轨迹 ${runId}（未连接后端）`);
}

export function demoFetchTraceDiff(): RunDiff {
  throw new Error('演示模式：没有可对比的运行轨迹（未连接后端）');
}

/* ------------------------------ 演示流式生成 ------------------------------- */

function abortError(): Error {
  const error = new Error('The user aborted a request.');
  error.name = 'AbortError';
  return error;
}

function sleep(ms: number, signal?: AbortSignal): Promise<void> {
  return new Promise((resolve, reject) => {
    if (signal?.aborted) {
      reject(abortError());
      return;
    }
    const timer = setTimeout(() => {
      signal?.removeEventListener('abort', onAbort);
      resolve();
    }, ms);
    const onAbort = () => {
      clearTimeout(timer);
      reject(abortError());
    };
    signal?.addEventListener('abort', onAbort, { once: true });
  });
}

const DEMO_STAGES = [
  { key: 'CLARIFY', label: '需求澄清' },
  { key: 'PLAN', label: '任务规划' },
  { key: 'GENERATE', label: '代码生成' },
  { key: 'VALIDATE', label: '质量校验' },
  { key: 'HEAL', label: '自检修复' },
] as const;

/**
 * 本地模拟五阶段流：事件形状与真实 SSE 契约一致，但每一步文案都标注演示，
 * 结果 tokens 恒为 0、model 标注离线 mock，不冒充真实模型产出。
 */
export async function demoStreamChat(
  request: ChatStreamRequest,
  handlers: { onEvent: (event: ParsedStreamEvent) => void; signal?: AbortSignal },
): Promise<void> {
  const { onEvent, signal } = handlers;
  const existing = request.projectId ? projects.get(request.projectId) : undefined;
  const projectId = existing?.id ?? nextId('demo-project');
  const title = (request.message.trim().slice(0, 24) || '未命名应用') + '（演示）';

  onEvent({ event: 'session', data: { projectId, created: !existing } });
  onEvent({ event: 'status', data: { text: '演示模式：本地 mock 生成中，未连接真实后端…' } });

  for (let i = 0; i < DEMO_STAGES.length; i += 1) {
    await sleep(450, signal);
    const stage = DEMO_STAGES[i];
    onEvent({
      event: 'stage',
      data: {
        stage: stage.key,
        label: stage.label,
        index: i + 1,
        total: DEMO_STAGES.length,
        detail: `演示模式 · ${stage.label}（本地模拟）`,
      },
    });
  }

  const html = demoPreviewHtml(title, request.message);
  const versionId = nextId('demo-version');
  const versionLabel = `v${(existing?.versions.length ?? 0) + 1}（演示）`;
  const now = new Date().toISOString();

  const project: DemoProject = existing ?? {
    id: projectId,
    name: title,
    prompt: request.message,
    files: [],
    versions: [],
    previewHtml: '',
    deployed: false,
    deployKey: null,
    deployedAt: null,
    updatedAt: now,
  };
  project.versions = [
    {
      id: versionId,
      label: versionLabel,
      createdAt: now,
      summary: `演示模式根据「${request.message.slice(0, 40)}」本地生成的示例`,
      active: true,
      healAttempts: 0,
      cost: 0,
      model: '演示模式（离线 mock）',
      tierLabel: '演示',
    },
    ...project.versions.map((v) => ({ ...v, active: false })),
  ];
  project.files = [{ path: 'index.html', content: html }];
  project.previewHtml = html;
  project.updatedAt = now;
  projects.set(projectId, project);

  onEvent({ event: 'file', data: { path: 'index.html', action: 'create', bytes: html.length } });
  await sleep(300, signal);
  onEvent({
    event: 'result',
    data: {
      projectId,
      versionId,
      versionLabel,
      summary: '演示模式：已在浏览器本地生成示例预览（未调用真实模型/后端）。自托管后端后可体验真实生成与自检修复。',
      files: project.files,
      previewHtml: html,
      selfHeal: { attempts: 0, recovered: true },
      model: '演示模式（离线 mock）',
      tierLabel: '演示',
      quality: [
        { id: 'demo', label: '演示数据标注', passed: true, detail: '本地 mock，未做真实质检' },
      ],
      tokens: {
        promptTokens: 0,
        completionTokens: 0,
        cost: 0,
        baselineCost: 0,
        savedPercent: 0,
        totalCost: 0,
        totalBaselineCost: 0,
        totalSavedPercent: 0,
        tier: 'LIGHT',
        model: '演示模式（离线 mock）',
        provider: 'demo',
        routeReason: 'GitHub Pages 静态演示，无后端',
        degraded: true,
      },
    },
  });
  onEvent({ event: 'done', data: { ok: true } });
}
