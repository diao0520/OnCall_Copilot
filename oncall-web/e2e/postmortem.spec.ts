import { mockSession } from './auth'
import { test, expect, type Page } from '@playwright/test'
import { pickOption, toggleCheckbox } from './ui'
const timestamp = '2026-11-07T01:00:00Z'
const incident = {
  incidentId: 'pm-inc',
  title: '复盘审核验收事件',
  severity: 'SEV2',
  status: 'CLOSED',
  service: 'order-service',
  environment: 'dev',
  cluster: 'local',
  namespace: 'postmortem',
  alertCount: 1,
  version: 5,
  assigneeId: 'operator',
  firstOccurredAt: timestamp,
  lastObservedAt: timestamp,
}
const content = {
  title: '连接池故障复盘',
  summary: '订单请求超时，人工处理后已恢复',
  rootCause: '待确认连接池容量不足',
  rootCauseConfirmed: false,
  impact: '订单服务短暂影响，范围待核实',
  actualActions: '人工检查连接池并记录实际操作',
  recoverySummary: '连续监控窗口满足恢复规则',
  limitations: '根因尚未完成因果确认',
  actionItems: 'operator 跟进容量评估，截止日期待确认',
}
async function setup(page: Page, user = 'admin', initial = 'IN_REVIEW', author = 'operator') {
  let status = initial,
    indexStatus: string | null = null,
    version = 1,
    revision = 1,
    ready = false,
    denied = false,
    currentContent = { ...content },
    created = initial !== 'EMPTY'
  const writes: Array<{ path: string; body: Record<string, unknown> }> = [],
    keys: string[] = []
  const view = () => ({
    postmortemId: 'pm1',
    incidentId: incident.incidentId,
    status,
    version,
    revision,
    authorId: author,
    reviewerId: status === 'APPROVED' || status === 'PUBLISHED' ? 'admin' : null,
    reviewReason: '人工核实记录',
    content: currentContent,
    snapshot: {
      incident,
      timeline: [{ eventType: 'INCIDENT_CLOSED', occurredAt: timestamp }],
      missing: ['尚未确认根因'],
    },
    contentHash: 'hash1',
    reviewedHash: status === 'APPROVED' || status === 'PUBLISHED' ? 'hash1' : null,
    kbDocumentId: status === 'PUBLISHED' || indexStatus !== null ? 'kb1' : null,
    kbVersionId: indexStatus !== null ? 'kbv1' : null,
    indexId: indexStatus !== null ? 'idx1' : null,
    indexStatus: indexStatus === 'INDEXING' && ready ? 'READY' : indexStatus,
    errorCode: null,
    createdAt: timestamp,
    updatedAt: timestamp,
    history: [
      {
        action: 'CREATE',
        actorId: author,
        reason: '真实记录模板',
        revision,
        occurredAt: timestamp,
      },
    ],
  })
  await page.route('**/api/v1/**', async (route) => {
    const request = route.request(),
      path = new URL(request.url()).pathname
    if (denied && (path.includes('postmortems') || path.endsWith('ticket-capabilities')))
      return route.fulfill({ status: 403, json: { code: 'TICKET_SCOPE_DENIED' } })
    if (['POST', 'PUT'].includes(request.method())) {
      const body = request.postDataJSON()
      writes.push({ path, body })
      keys.push(request.headers()['idempotency-key'] ?? '')
      expect(request.headers()['x-oncall-client']).toBe('web')
      expect(keys.at(-1)).toBeTruthy()
      if (path.endsWith('/postmortems')) {
        created = true
        status = 'DRAFT'
      } else if (request.method() === 'PUT') {
        currentContent = {
          ...currentContent,
          ...body,
          actionRegister: body.actionRegister?.map(
            (item: { itemId: string | null }, index: number) => ({
              ...item,
              itemId: item.itemId ?? 'action-' + index,
            }),
          ),
        }
        version++
      } else if (path.endsWith('/actions')) {
        version++
        if (body.action === 'APPROVE') status = 'APPROVED'
        if (body.action === 'REJECT') status = 'CHANGES_REQUESTED'
        if (body.action === 'SUBMIT') status = 'IN_REVIEW'
        if (body.action === 'PUBLISH') {
          status = 'PUBLISHED'
          indexStatus = 'INDEXING'
        }
        if (body.action === 'WITHDRAW') {
          status = 'WITHDRAWN'
          indexStatus = 'REVOKED'
        }
        if (body.action === 'REVISE') {
          status = 'DRAFT'
          revision++
        }
      }
      return route.fulfill({ json: { code: 'OK', data: view() } })
    }
    const data = path.endsWith('/auth/me')
      ? { username: user }
      : path.endsWith('/ticket-capabilities')
        ? {
            canRequest: true,
            canApprove: user === 'admin',
            canExecute: true,
            canAssign: user === 'admin',
            services: ['order-service'],
            environments: ['dev'],
            assignees: ['admin', 'operator'],
          }
        : path.endsWith('/postmortems')
          ? created
            ? [view()]
            : []
          : path.endsWith('/postmortems/pm1')
            ? view()
            : path.endsWith('/postmortems/pm1/revisions')
              ? [
                  {
                    revision,
                    status,
                    content: currentContent,
                    snapshot: { incident },
                    contentHash: 'hash1',
                    reviewedHash: null,
                    kbVersionId: 'kbv1',
                    indexStatus,
                  },
                ]
              : path.endsWith('/incidents/' + incident.incidentId)
                ? incident
                : path.endsWith('/timeline') || path.endsWith('/alerts')
                  ? { items: [], total: 0, page: 1, size: 20 }
                  : { items: [incident], total: 1, page: 1, size: 20 }
    return route.fulfill({ json: { code: 'OK', data } })
  })
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill(user)
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: '复盘与知识', exact: true }).click()
  const panel = page.getByRole('region', { name: '复盘审核与知识回灌' })
  return {
    panel,
    writes,
    keys,
    setReady() {
      ready = true
    },
    deny() {
      denied = true
    },
    view,
  }
}
test('审核、发布、索引READY与撤回独立，撤权清正文', async ({ page }) => {
  const fixture = await setup(page)
  await fixture.panel.getByRole('button', { name: content.title, exact: false }).click()
  await expect(fixture.panel.getByLabel('根因与依据')).toHaveValue(content.rootCause)
  await fixture.panel.getByLabel('操作或审核说明').fill('已核实实际处置，仍保留未确认根因')
  await fixture.panel.getByRole('button', { name: '批准当前版本' }).click()
  await expect(fixture.panel.getByRole('button', { name: '发布并回灌知识' })).toBeVisible()
  await fixture.panel.getByLabel('操作或审核说明').fill('批准版本发布')
  await fixture.panel.getByRole('button', { name: '发布并回灌知识' }).click()
  await expect(
    fixture.panel.getByText('已发布，尚不可检索', { exact: false }).first(),
  ).toBeVisible()
  expect(fixture.writes.map((x) => x.body.action)).toEqual(['APPROVE', 'PUBLISH'])
  fixture.setReady()
  await fixture.panel.getByRole('button', { name: '刷新复盘' }).click()
  await fixture.panel.getByRole('button', { name: content.title, exact: false }).click()
  await expect(fixture.panel.getByText('已入库，可检索', { exact: false }).first()).toBeVisible()
  await fixture.panel.getByLabel('操作或审核说明').fill('敏感内容撤回')
  await fixture.panel.getByRole('button', { name: '撤回全部修订与关联知识' }).click()
  await expect(fixture.panel.getByText('已撤回，不可检索', { exact: false }).first()).toBeVisible()
  fixture.deny()
  await fixture.panel.getByRole('button', { name: '刷新复盘' }).click()
  await expect(fixture.panel.getByLabel('根因与依据')).toHaveCount(0)
  await expect(fixture.panel.getByText(content.title, { exact: true })).toHaveCount(0)
})
test('作者编辑模板草稿，提交审核后不能自审', async ({ page }) => {
  const { panel, writes } = await setup(page, 'operator', 'EMPTY', 'operator')
  await panel.getByRole('button', { name: '从事件记录生成复盘草稿' }).click()
  await expect(panel.getByLabel('故障概述')).toHaveValue(content.summary)
  await panel.getByLabel('根因与依据').fill('人工核实数据库事务耗时，保留证据来源')
  await toggleCheckbox(panel, '我已人工核实根因')
  await panel.getByRole('button', { name: '保存草稿' }).click()
  await expect(panel.getByText('草稿已保存，修改内容需提交人工审核。')).toBeVisible()
  await panel.getByLabel('操作或审核说明').fill('已补充人工依据，请审核')
  await panel.getByRole('button', { name: '提交人工审核' }).click()
  await expect(panel.getByRole('button', { name: '批准当前版本' })).toHaveCount(0)
  await expect(panel.getByText('作者不能审核自己的版本，请另一位具权人员审核。')).toBeVisible()
  expect(writes.some((x) => x.body.rootCauseConfirmed === true)).toBe(true)
})
test('已发布修订新版本需重新审核，历史正文可查看', async ({ page }) => {
  const { panel } = await setup(page, 'operator', 'PUBLISHED', 'operator')
  await panel.getByRole('button', { name: content.title, exact: false }).click()
  await panel.getByLabel('操作或审核说明').fill('补充故障经验')
  await panel.getByRole('button', { name: '创建修订版本' }).click()
  await expect(panel.getByText('第2版 · 草稿', { exact: true })).toBeVisible()
  await expect(panel.getByRole('button', { name: '发布并回灌知识' })).toHaveCount(0)
  await panel.getByRole('button', { name: '查看历史版本正文' }).click()
  await expect(panel.getByText('历史版本内容与审核摘要')).toBeVisible()
})
test('移动端复盘正文与未知项展示无横向溢出', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const { panel } = await setup(page, 'operator', 'DRAFT', 'operator')
  await panel.getByRole('button', { name: content.title, exact: false }).click()
  await panel.getByRole('heading', { name: '复盘审核与知识回灌' }).scrollIntoViewIfNeeded()
  await expect(panel.getByLabel('未确认事项与限制')).toHaveValue(content.limitations)
  const box = await panel.boundingBox()
  expect(box?.width).toBeLessThanOrEqual(390)
  await page.screenshot({ path: 'test-results/postmortem-mobile.png', fullPage: true })
})

test('修订草稿没有当前知识ID时仍可撤回全部已发布版本', async ({ page }) => {
  const fixture = await setup(page, 'admin', 'DRAFT', 'operator')
  expect(fixture.view().kbDocumentId).toBeNull()
  await fixture.panel.getByRole('button', { name: content.title, exact: false }).click()
  await fixture.panel.getByLabel('操作或审核说明').fill('停止旧已发布版本检索，撤回所有修订')
  await fixture.panel.getByRole('button', { name: '撤回全部修订与关联知识' }).click()
  await expect(fixture.panel.getByText('已撤回，不可检索', { exact: false }).first()).toBeVisible()
  expect(fixture.writes.at(-1)?.body.action).toBe('WITHDRAW')
  await expect(fixture.panel.getByRole('button', { name: '撤回全部修订与关联知识' })).toHaveCount(0)
})

test('结构化行动项从草稿提交并在送审后只读展示', async ({ page }) => {
  const { panel, writes } = await setup(page, 'operator', 'DRAFT')
  await panel.getByRole('button', { name: content.title, exact: false }).click()
  await panel.getByRole('button', { name: '添加行动项' }).click()
  const item = panel.getByRole('group', { name: '行动项 1' })
  await item.getByLabel('内容', { exact: true }).fill('复核连接池告警')
  await item.getByLabel('负责人账号').fill('operator')
  await item.getByLabel('截止日期').fill('2027-02-01')
  await pickOption(item, '状态', '处理中')
  await panel.getByRole('button', { name: '保存草稿' }).click()
  await expect(panel.getByRole('status').filter({ hasText: '草稿已保存' })).toBeVisible()
  expect(writes.at(-1)?.body.actionRegister).toEqual([
    {
      itemId: null,
      title: '复核连接池告警',
      ownerId: 'operator',
      dueDate: '2027-02-01',
      status: 'IN_PROGRESS',
    },
  ])
  await panel.getByLabel('操作或审核说明').fill('复核行动项信息')
  await panel.getByRole('button', { name: '提交人工审核' }).click()
  await expect(item.getByLabel('内容', { exact: true })).toHaveValue('复核连接池告警')
  await expect(item.getByLabel('状态')).toBeDisabled()
  await expect(panel.getByRole('button', { name: '添加行动项' })).toHaveCount(0)
})
