import { describe, expect, it } from 'vitest';
import {
  demoDeployProject,
  demoFetchProjects,
  demoFetchUsage,
  demoStreamChat,
  shouldFallbackToDemo,
} from '../api/demo';
import { ApiError } from '../api/client';
import type { ParsedStreamEvent } from '../types';

/** 演示降级层：标注诚实、鉴权/限流不降级、取消可中断。 */
describe('demo 降级数据层', () => {
  it('仅后端不可达（网络错误/404/405/501）才降级，401/403/429/Abort 不降级', () => {
    expect(shouldFallbackToDemo(new TypeError('Failed to fetch'))).toBe(true);
    expect(shouldFallbackToDemo(new ApiError('x', 404))).toBe(true);
    expect(shouldFallbackToDemo(new ApiError('x', 405))).toBe(true);
    expect(shouldFallbackToDemo(new ApiError('x', 401))).toBe(false);
    expect(shouldFallbackToDemo(new ApiError('x', 403))).toBe(false);
    expect(shouldFallbackToDemo(new ApiError('x', 429))).toBe(false);
    const abort = new Error('aborted');
    abort.name = 'AbortError';
    expect(shouldFallbackToDemo(abort)).toBe(false);
  });

  it('种子项目与用量都显式标注演示、用量恒为零', () => {
    expect(demoFetchProjects().length).toBeGreaterThan(0);
    expect(demoFetchProjects()[0].name).toContain('演示');
    const usage = demoFetchUsage();
    expect(usage.cost).toBe(0);
    expect(usage.baselineNote).toContain('演示');
  });

  it('演示发布只产生 demo- 前缀密钥', () => {
    const info = demoDeployProject('demo-todo');
    expect(info.deployKey.startsWith('demo-')).toBe(true);
  });

  it('演示流走完五阶段并产出标注演示的 result', async () => {
    const events: ParsedStreamEvent[] = [];
    await demoStreamChat(
      { projectId: null, message: '做一个记账页面', trigger: 'USER', errors: null },
      { onEvent: (e) => events.push(e) },
    );
    expect(events.filter((e) => e.event === 'stage')).toHaveLength(5);
    const result = events.find((e) => e.event === 'result');
    expect(result?.event).toBe('result');
    if (result?.event === 'result') {
      expect(result.data.model).toContain('演示');
      expect(result.data.tokens.cost).toBe(0);
      expect(result.data.previewHtml).toContain('演示模式');
    }
    expect(events[events.length - 1]?.event).toBe('done');
  });

  it('演示流可被 AbortSignal 取消', async () => {
    const controller = new AbortController();
    const run = demoStreamChat(
      { projectId: null, message: 'x', trigger: 'USER', errors: null },
      { onEvent: () => undefined, signal: controller.signal },
    );
    controller.abort();
    await expect(run).rejects.toMatchObject({ name: 'AbortError' });
  });
});
