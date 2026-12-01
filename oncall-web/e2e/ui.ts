import { expect, type Locator, type Page } from '@playwright/test'

/** 作用域：整页，或某个对话框 / region / 卡片。 */
export type Scope = Page | Locator

/**
 * 把 `getByLabel(...)` 解析出的 Element Plus 选择器控件，换成可点击的下拉容器。
 *
 * `el-select` 渲染成 `<div class="el-select"><div class="el-select__wrapper">…`，
 * 内部只读 `<input role="combobox">` 被占位元素覆盖，直接点 input 会报
 * "intercepts pointer events"，必须点上层的 `el-select__wrapper`。
 *
 * 注意：`el-select` 会把 aria-label 同时挂在 input 和 dropdown 的
 * `<ul role="listbox">` 上，所以这里必须取 `.first()`。
 */
export function selectBox(scope: Scope, label: string): Locator {
  return scope
    .getByLabel(label, { exact: true })
    .first()
    .locator('xpath=ancestor::div[contains(@class,"el-select__wrapper")][1]')
}

function dropdown(page: Page): Locator {
  // 所有下拉面板都 teleport 到 body 且常驻 DOM，只能取当前可见的那个。
  return page.locator('.el-select-dropdown:visible').getByRole('option')
}

/**
 * 打开下拉面板并返回其中可见的选项。
 *
 * 通过 `aria-controls` 精确定位当前控件对应的 listbox，避免页面上多个
 * 残留下拉面板互相干扰。
 */
async function openOptions(box: Locator): Promise<Locator> {
  await box.scrollIntoViewIfNeeded()
  await box.click()
  const page = box.page()
  const controls = await box.locator('input[role="combobox"]').getAttribute('aria-controls')
  const list = controls ? page.locator(`[id="${controls}"]`) : null
  if (list && (await list.count()) > 0) {
    await expect(list).toBeVisible()
    return list.getByRole('option')
  }
  await expect(page.locator('.el-select-dropdown:visible')).toBeVisible()
  return dropdown(page)
}

/**
 * 点击下拉项。
 *
 * 面板带展开动画，部分容器里位置长期抖动会让 Playwright 的 "stable"
 * 检查一直等到超时；而 `click({ force: true })` 虽然跳过检查，却可能落点
 * 偏移导致选项没被选中。这里直接派发 click 事件，既不等待稳定性也保证
 * 事件落在 `<li role="option">` 上。
 */
async function chooseOption(option: Locator): Promise<void> {
  await expect(option).toBeVisible()
  await option.dispatchEvent('click')
}

/**
 * 选择 `el-select` 的选项，替代原生 `<select>` 的 `selectOption()`。
 *
 * 选项文本可能被渲染成「标签」+「取值」两行（例如 `BM25 稀疏检索` /
 * `Sparse / BM25`），所以按包含关系匹配，并取可见下拉中的第一个命中项。
 */
export async function pickOption(scope: Scope, label: string, text: string): Promise<void> {
  const box = selectBox(scope, label)
  const options = await openOptions(box)
  const option = options.filter({ hasText: text }).first()
  await chooseOption(option)
}

/**
 * 按序号选择选项，用于选项文本里不含业务主键的场景（例如历史诊断记录只展示时间）。
 */
export async function pickOptionAt(scope: Scope, label: string, index: number): Promise<void> {
  const box = selectBox(scope, label)
  const options = await openOptions(box)
  await chooseOption(options.nth(index))
}

/** 断言 `el-select` 当前选中的文本。 */
export async function expectSelected(
  scope: Scope,
  label: string,
  text: string,
): Promise<void> {
  await expect(selectBox(scope, label)).toContainText(text)
}

/**
 * 取 `el-select` 内部可输入的 `<input role="combobox">`。
 *
 * `filterable` / `allow-create` 的 `el-select` 会把 aria-label 同时挂在
 * input 和 dropdown 的 `<ul role="listbox">` 上，`getByLabel` 会命中两个
 * 元素并触发 strict mode violation，所以这里固定取 `.first()`。
 */
export function comboboxInput(scope: Scope, label: string): Locator {
  return scope.getByLabel(label, { exact: true }).first()
}

/**
 * 勾选 / 取消 `el-checkbox`。
 *
 * Element Plus 把真实 `<input class="el-checkbox__original">` 设为不可见
 * （`opacity: 0`、零尺寸），Playwright 的 `check()` 会因
 * "element is not visible" 或 "outside of the viewport" 失败；
 * 这里改为点击包裹它的 `<label class="el-checkbox">`。
 */
export async function toggleCheckbox(
  scope: Scope,
  name: string,
  checked = true,
): Promise<void> {
  // 有些复选框的可访问名是「标题 + 补充说明」的长文本，精确匹配会落空，
  // 这时退回包含匹配。
  let input = scope.getByRole('checkbox', { name, exact: true }).first()
  if ((await input.count()) === 0) {
    input = scope.getByRole('checkbox', { name, exact: false }).first()
  }
  const label = input.locator('xpath=ancestor::label[1]')
  await expect(label).toBeVisible()
  if ((await input.isChecked()) !== checked) await label.click()
}
