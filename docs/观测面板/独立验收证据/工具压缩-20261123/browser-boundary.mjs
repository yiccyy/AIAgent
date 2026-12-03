// 使用真实浏览器核对独立边界样本与失败恢复；网络故障只作用于本浏览器上下文。
import fs from 'node:fs/promises';
import path from 'node:path';
import { fileURLToPath } from 'node:url';
import { createRequire } from 'node:module';
const require = createRequire(import.meta.url);
const { chromium } = require('/Users/cy/.cache/codex-runtimes/codex-primary-runtime/dependencies/node/node_modules/playwright');
const output = path.dirname(fileURLToPath(import.meta.url));
const fixture = JSON.parse(await fs.readFile(`${output}/boundary-fixtures.json`));
const root = '/Users/cy/Documents/AI/AIAgent';
const browser = await chromium.launch({ headless: true, executablePath:
  '/Users/cy/Library/Caches/ms-playwright/chromium-1228/chrome-mac-x64/Google Chrome for Testing.app/Contents/MacOS/Google Chrome for Testing' });
const page = await browser.newPage({ viewport: { width: 1440, height: 1000 } });
page.setDefaultTimeout(15000);
const errors = [];
page.on('pageerror', error => errors.push(error.message));
const result = { checks: [], errors };
const prefix = 'http://127.0.0.1:5173/management/observability';
const query = new URLSearchParams(fixture.window).toString();
await page.goto(`${prefix}?${query}`);
await page.getByLabel('管理员账号').fill('core-acceptance');
await page.getByLabel('密码', { exact: true }).fill((await fs.readFile(
  `${root}/.local/observability/core-acceptance/controlled-admin-password`, 'utf8')).trim());
await page.getByRole('button', { name: '登录管理端' }).click();
await page.getByRole('heading', { name: '运行总览' }).waitFor();
for (const name of ['allNotExecuted', 'missingStart', 'lostTerminal', 'overlap', 'zero', 'long']) {
  await page.goto(`${prefix}/tasks/${fixture.tasks[name]}?${query}`);
  await page.getByLabel('工具与上下文压缩摘要').waitFor();
  result.checks.push({ name, text: await page.getByLabel('工具与上下文压缩摘要').innerText() });
  if (name !== 'long') continue;
  await page.getByRole('link', { name: '定位压缩节点' }).click();
  await page.getByLabel('已定位的调用', { exact: true }).waitFor();
  result.checks.push({ name: '长链首屏外定位', focused: await page.locator('.obs-node-focus').innerText() });
  await page.screenshot({ path: `${output}/desktop-long-focus.png`, fullPage: true });
  await page.getByRole('button', { name: '继续读取执行节点' }).click();
  await page.getByText('已加载 59 个节点', { exact: false }).waitFor();
  result.checks.push({ name: '加载后无重复定位', count: await page.locator('.obs-node-focus').count(),
    outsideCount: await page.getByLabel('已定位的调用', { exact: true }).count() });
  await page.reload();
  await page.getByLabel('已定位的调用', { exact: true }).waitFor();
}

// 读取成功后制造一次明确请求失败，验证旧值与旧读取时刻保留并可恢复。
await page.goto(`${prefix}?${query}`);
await page.locator('.obs-data-time').waitFor();
const before = await page.locator('.obs-data-time').innerText();
await page.route('**/api/agent/management/observability/overview?**', route => route.fulfill({
  status: 503, contentType: 'application/json', body: JSON.stringify({ code: 'OBS_SOURCE_UNAVAILABLE',
    message: '独立验收模拟请求暂不可用' }) }));
await page.getByRole('button', { name: /刷新数据/ }).click();
await page.getByText('独立验收模拟请求暂不可用', { exact: false }).waitFor();
const after = await page.locator('.obs-data-time').innerText();
result.checks.push({ name: '刷新失败保留旧数据与时刻', before, after,
  cards: await page.locator('.obs-metric').count() });
await page.screenshot({ path: `${output}/overview-refresh-error.png`, fullPage: true });
await page.unroute('**/api/agent/management/observability/overview?**');
await page.getByRole('button', { name: /刷新数据/ }).click();
await page.getByText('独立验收模拟请求暂不可用', { exact: false }).waitFor({ state: 'hidden' });
result.checks.push({ name: '请求恢复后错误消失', cards: await page.locator('.obs-metric').count() });
await fs.writeFile(`${output}/browser-boundary-result.json`, JSON.stringify(result, null, 2));
console.log(JSON.stringify(result, null, 2));
await browser.close();
