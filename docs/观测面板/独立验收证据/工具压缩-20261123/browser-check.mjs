// 独立使用真实Chromium操作产品，不记录登录表单、Cookie、HAR或追踪文件。
import fs from 'node:fs/promises';
import path from 'node:path';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
const require = createRequire(import.meta.url);
const { chromium } = require('/Users/cy/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright');
const root = '/Users/cy/Documents/AI/AIAgent';
const output = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(await fs.readFile(`${root}/.local/observability/tool-compression-20261123/fixtures.json`));
const browser = await chromium.launch({ headless: true, executablePath:
  '/Users/cy/Library/Caches/ms-playwright/chromium-1228/chrome-mac-x64/Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing' });
const context = await browser.newContext({ viewport: { width: 1440, height: 1100 } });
const page = await context.newPage();
page.setDefaultTimeout(15000);
const errors = [];
page.on('pageerror', error => errors.push(error.message));
const result = { checks: [], errors };
const query = new URLSearchParams(fixture.window).toString();
const home = `http://127.0.0.1:5173/management/observability?${query}`;

// 1、使用实际登录表单；2、等待管理页面；3、仅在表单消失后保存截图。
await page.goto(home);
await page.getByLabel('管理员账号').fill('core-acceptance');
await page.getByLabel('密码', { exact: true }).fill((await fs.readFile(
  `${root}/.local/observability/core-acceptance/controlled-admin-password`, 'utf8')).trim());
await page.getByRole('button', { name: '登录管理端' }).click();
await page.getByRole('heading', { name: '运行总览' }).waitFor();
await page.getByRole('link', { name: /实际执行成功率：25\.0%/ }).first().waitFor();
result.checks.push({ name: '首页四张任务主卡', count: await page.locator('.obs-metric').count() });
result.checks.push({ name: '首页工具成功率', text: await page.locator('.obs-execution-rate').first().innerText() });
await page.screenshot({ path: `${output}/desktop-overview.png`, fullPage: true });
await page.getByRole('link', { name: /实际执行成功率：25\.0%/ }).first().click();
await page.getByRole('heading', { name: '任务记录', exact: true }).waitFor();
await page.locator('.obs-task-link').first().waitFor();
result.checks.push({ name: '成功率下钻URL', url: page.url(), taskCount: await page.locator('.obs-task-link').count() });
await page.locator('.obs-task-link').first().click();
await page.getByLabel('工具与上下文压缩摘要').waitFor();
result.checks.push({ name: '下钻详情', url: page.url(), text: await page.getByLabel('工具与上下文压缩摘要').innerText() });
await page.getByRole('link', { name: '← 返回任务列表' }).click();
await page.getByRole('heading', { name: '任务记录', exact: true }).waitFor();
result.checks.push({ name: '返回保留执行筛选', url: page.url() });

// 压缩状态逐项从实际接口读取，截图与文案均来自真实页面渲染。
for (const name of ['complete', 'notApplied', 'legacy', 'partial', 'running', 'invalid', 'prepareFailed']) {
  await page.goto(`http://127.0.0.1:5173/management/observability/tasks/${fixture.tasks[name]}?${query}`);
  await page.getByLabel('工具与上下文压缩摘要').waitFor();
  const summary = page.getByLabel('工具与上下文压缩摘要');
  result.checks.push({ name, text: await summary.innerText() });
  await page.screenshot({ path: `${output}/desktop-${name}.png`, fullPage: true });
  if (name === 'complete') {
    await page.getByRole('link', { name: '定位压缩节点' }).click();
    await page.locator('.obs-node-focus').waitFor();
    result.checks.push({ name: '压缩定位', url: page.url(), text: await page.locator('.obs-node-focus').innerText() });
    await page.getByRole('button', { name: '刷新任务链路', exact: true }).click();
    await page.locator('.obs-node-focus').waitFor();
    await page.reload();
    await page.locator('.obs-node-focus').waitFor();
    result.checks.push({ name: '刷新与重新进入保持定位', url: page.url(), focusCount: await page.locator('.obs-node-focus').count() });
    await page.getByRole('tab', { name: '分类明细' }).click();
    await page.getByRole('tab', { name: '人工反馈' }).click();
    await page.getByRole('tab', { name: '执行时间线' }).click();
  }
}
await page.setViewportSize({ width: 390, height: 844 });
await page.goto(home);
await page.getByRole('link', { name: /实际执行成功率：25\.0%/ }).first().waitFor();
await page.screenshot({ path: `${output}/mobile-overview.png`, fullPage: true });
result.checks.push({ name: '手机总览宽度', size: await page.evaluate(() => ({
  viewport: innerWidth, content: document.documentElement.scrollWidth })) });
await page.goto(`http://127.0.0.1:5173/management/observability/tasks/${fixture.tasks.complete}?${query}`);
await page.getByLabel('工具与上下文压缩摘要').waitFor();
await page.getByRole('link', { name: '定位压缩节点' }).focus();
await page.keyboard.press('Enter');
await page.locator('.obs-node-focus').waitFor();
await page.screenshot({ path: `${output}/mobile-complete.png`, fullPage: true });
result.checks.push({ name: '手机详情与键盘定位', size: await page.evaluate(() => ({
  viewport: innerWidth, content: document.documentElement.scrollWidth })), url: page.url() });
await fs.writeFile(`${output}/browser-result.json`, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
await browser.close();
