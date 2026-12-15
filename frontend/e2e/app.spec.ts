import { expect, test, type Page } from '@playwright/test';

/**
 * C8 E2E 回归：生成 → 取消 → 再次生成 → 回滚 → 发布。
 *
 * 前置条件（满足时才真跑，否则整组 skip）：
 * 1. CODECANVAS_E2E=1
 * 2. 后端（含 CODECANVAS_API_KEY）与前端 dev server 可达
 * 3. 浏览器二进制已安装：npx playwright install chromium
 *
 * 稳定性约定（run 49495921459 复盘后加固）：
 * - 「生成结束」以停止按钮消失为准——输入框在生成中并不禁用，
 *   旧版等输入框 enabled 会立即返回，属假等待、后续断言全靠运气。
 * - 回滚必须走「版本」页签里的回滚按钮；旧版用 [class*="version"]
 *   会匹配到嵌套元素、点到非按钮节点，且页签未打开时根本不存在。
 * - 发布按钮用 exact 名称，避免误匹配「作品广场」等含发布字样的按钮。
 */

test.skip(process.env.CODECANVAS_E2E !== '1',
  'E2E 未启用：设置 CODECANVAS_E2E=1 并确保前后端可达后运行');

const API_KEY = process.env.CODECANVAS_API_KEY ?? '';
const REQUIREMENT = process.env.CODECANVAS_E2E_PROMPT ?? '做一个番茄钟计时页面';

function composer(page: Page) {
  return page.locator('[data-testid="composer-input"]');
}

function stopButton(page: Page) {
  return page.getByRole('button', { name: /停止/ });
}

/** 等待一轮生成真正结束：停止按钮消失（streaming 状态收敛）。 */
async function waitForRunFinished(page: Page): Promise<void> {
  await expect(stopButton(page)).toBeHidden({ timeout: 180_000 });
  await expect(composer(page)).toBeEnabled();
}

async function send(page: Page, text: string): Promise<void> {
  const input = composer(page);
  await input.fill(text);
  await input.press('Enter');
}

test.beforeEach(async ({ page }) => {
  if (API_KEY) {
    await page.addInitScript((key) => {
      (window as unknown as { __CODECANVAS_API_KEY__?: string }).__CODECANVAS_API_KEY__ = key;
    }, API_KEY);
  }
});

test('生成 → 取消 → 再次生成 → 回滚 → 发布 全链路', async ({ page }) => {
  await page.goto('/');

  // ---------- 1. 生成 ----------
  await send(page, REQUIREMENT);

  // 流式过程必须出现阶段或状态反馈（而不是黑盒卡死）
  await expect(page.getByText(/正在|生成|写|规划/).first()).toBeVisible({ timeout: 30_000 });
  await waitForRunFinished(page);
  await expect(page.locator('iframe').first()).toBeVisible({ timeout: 60_000 });

  // ---------- 2. 取消 ----------
  await send(page, '再给页面加一个深色模式');
  const stop = stopButton(page);
  try {
    await expect(stop).toBeVisible({ timeout: 15_000 });
    await stop.click();
    await expect(page.getByText(/已停止生成/)).toBeVisible({ timeout: 10_000 });
  } catch {
    // 离线 MOCK 引擎可能在断言前就已生成完：此时等它收敛即可，
    // 取消路径的确定性覆盖由 useAgentStream 单测承担，不在此假装测到。
    await waitForRunFinished(page);
  }
  // 取消/结束后必须能立刻发起新一轮生成（回归点：输入框不被锁死）
  await expect(composer(page)).toBeEnabled();

  // ---------- 3. 再次生成（凑齐两个版本供回滚） ----------
  await send(page, '把标题改成我的番茄钟');
  await waitForRunFinished(page);
  await expect(page.locator('iframe').first()).toBeVisible({ timeout: 60_000 });

  // ---------- 4. 回滚 ----------
  await page.getByRole('tab', { name: '版本' }).click();
  const versionItems = page.locator('.version-item');
  await expect(versionItems.first()).toBeVisible({ timeout: 10_000 });
  expect(await versionItems.count()).toBeGreaterThanOrEqual(2);
  // 非当前版本才有回滚按钮；点最后一个（最早版本）的回滚
  await page.getByRole('button', { name: /回滚/ }).last().click();
  await expect(page.getByText(/已回滚到所选版本/)).toBeVisible({ timeout: 15_000 });
  await page.getByRole('tab', { name: '预览' }).click();
  await expect(page.locator('iframe').first()).toBeVisible();

  // ---------- 5. 发布 ----------
  // TopBar「发布」按钮点击后直接异步发布，成功弹出「发布结果」对话框。
  await page.getByRole('button', { name: '发布', exact: true }).click();
  const deployDialog = page.getByRole('dialog', { name: '发布结果' });
  await expect(deployDialog).toBeVisible({ timeout: 30_000 });
  // 分享链接（/a/{key}）在结果对话框的输入框 value 中
  await expect(deployDialog.locator('input.deploy-link')).toHaveValue(/\/a\//, { timeout: 10_000 });
});
