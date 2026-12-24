import { expect, test } from '@playwright/test'
import { pickOption } from './ui'
import { mockSession } from './auth'
import type { Incident, IncidentRelation, TimelineEntry } from '../src/types'

test('按权限查看、分页选择、关联、切换详情并解除关联', async ({ page }) => {
  const occurredAt = '2026-11-21T02:00:00Z'
  const source: Incident = {
    incidentId: 'source',
    title: '支付延迟',
    status: 'CLOSED',
    severity: 'SEV2',
    service: 'payment',
    environment: 'dev',
    cluster: 'local',
    namespace: null,
    alertCount: 1,
    version: 1,
    assigneeId: null,
    firstOccurredAt: occurredAt,
    lastObservedAt: occurredAt,
  }
  const target = { ...source, incidentId: 'target', title: '数据库连接超时', service: 'database' }
  const relation: IncidentRelation = {
    relationId: 'relation-1',
    type: 'RELATED',
    otherIncident: target,
    reason: '同一时段出现连接超时',
    createdBy: 'operator',
    createdAt: occurredAt,
    unlinkReason: null,
    unlinkedBy: null,
    unlinkedAt: null,
  }
  let canWrite = false
  let linked = false
  let createKey = ''
  let pickerRequests = 0
  const timelines: Record<string, TimelineEntry[]> = { source: [], target: [] }
  const pageOf = (items: TimelineEntry[], page: number, size = 20) => ({
    items: items.slice((page - 1) * size, page * size),
    total: items.length,
    page,
    size,
  })

  await page.route('**/api/v1/**', async (route) => {
    const request = route.request()
    const url = new URL(request.url())
    const [, , resource, incidentId, operation] = url.pathname.split('/').filter(Boolean)
    const pageNumber = Number(url.searchParams.get('page') ?? 1)
    expect(request.headers().authorization).toBe('Bearer browser-test-session')
    let data: unknown
    if (resource === 'auth' && incidentId === 'me') {
      data = { username: 'operator', roles: [], permissions: canWrite ? ['incident:write'] : [] }
    } else if (resource === 'incidents' && !incidentId) {
      const picking = url.searchParams.has('environment')
      if (picking) {
        pickerRequests++
        expect(url.searchParams.get('environment')).toBe('dev')
        expect(url.searchParams.get('size')).toBe('20')
      }
      data = {
        items: picking && pageNumber === 2 ? [target] : [source],
        total: picking ? 21 : 1,
        page: pageNumber,
        size: 20,
      }
    } else if (url.pathname === '/api/v1/admin/sources') data = []
    else if (operation === 'alerts') data = { items: [], total: 0, page: pageNumber, size: 20 }
    else if (operation === 'timeline')
      data = pageOf(timelines[incidentId], Number(url.searchParams.get('page') ?? 1))
    else if (operation === 'relations' && request.method() === 'GET') {
      expect(url.searchParams.toString()).toBe('page=1&size=20&history=false')
      const visible = linked || !canWrite
      data = {
        items: visible
          ? [{ ...relation, otherIncident: incidentId === 'source' ? target : source }]
          : [],
        total: Number(visible),
        page: 1,
        size: 20,
      }
    } else if (url.pathname.endsWith('/source/relations')) {
      expect(request.method()).toBe('POST')
      expect(request.postDataJSON()).toEqual({
        targetIncidentId: target.incidentId,
        reason: relation.reason,
      })
      const key = request.headers()['idempotency-key']
      expect(key).toBeTruthy()
      if (!createKey) {
        createKey = key
        await route.fulfill({ status: 503, json: { message: '关联暂不可用' } })
        return
      }
      expect(key).toBe(createKey)
      linked = true
      timelines.source.push({
        id: 'linked',
        eventType: 'INCIDENT_RELATED',
        summary: '已记录事件关联',
        actorId: 'operator',
        occurredAt,
      })
      data = relation
    } else if (url.pathname.endsWith('/target/relations/relation-1/unlink')) {
      expect(request.method()).toBe('POST')
      expect(request.headers()['idempotency-key']).toBeUndefined()
      expect(request.postDataJSON()).toEqual({ reason: '排查确认是独立故障' })
      linked = false
      timelines.target.push({
        id: 'unlinked',
        eventType: 'INCIDENT_UNLINKED',
        summary: '已记录解除关联',
        actorId: 'operator',
        occurredAt,
      })
      data = {
        ...relation,
        otherIncident: source,
        unlinkReason: '排查确认是独立故障',
        unlinkedBy: 'operator',
        unlinkedAt: occurredAt,
      }
    } else if (resource === 'incidents' && !operation)
      data = incidentId === 'source' ? source : target
    else throw new Error('未配置的测试请求 ' + url.pathname)
    await route.fulfill({ json: { data } })
  })
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('operator')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: /^登录工作/ }).click()

  const dialog = page.getByRole('dialog')
  const relationsTab = dialog.getByRole('button', { name: '关联事件', exact: true })
  const addButton = dialog.getByRole('button', { name: '新增关联' })
  const timelineTab = dialog.getByRole('button', { name: /活动时间线/ })
  await page.getByRole('button', { name: source.title, exact: true }).click()
  await relationsTab.click()
  await expect(dialog.getByText('当前账号仅可查看关联事件')).toBeVisible()
  await expect(dialog.getByRole('button', { name: target.title, exact: true })).toBeVisible()
  await expect(addButton).toHaveCount(0)
  await expect(dialog.getByRole('button', { name: '解除关联', exact: true })).toHaveCount(0)
  expect(pickerRequests).toBe(0)
  await dialog.getByRole('button', { name: '关闭详情' }).click()

  canWrite = true
  await page.getByRole('button', { name: source.title, exact: true }).click()
  await relationsTab.click()
  await addButton.click()
  await expect(dialog.getByText('本页没有可选事件')).toBeVisible()
  await dialog.getByRole('button', { name: '候选下一页' }).click()
  await pickOption(dialog, '对端事件', target.title)
  await dialog.getByLabel('关联理由', { exact: true }).fill('  ')
  const createButton = dialog.getByRole('button', { name: '确认关联', exact: true })
  await expect(createButton).toBeDisabled()
  await dialog.getByLabel('关联理由', { exact: true }).fill(` ${relation.reason} `)
  await createButton.click()
  await expect(dialog.getByRole('alert')).toContainText('关联暂不可用')
  await createButton.click()
  await expect(dialog.getByText(relation.reason, { exact: true })).toBeVisible()

  await timelineTab.click()
  await expect(dialog.getByText('已记录事件关联')).toBeVisible()
  await relationsTab.click()
  await dialog.getByRole('button', { name: target.title, exact: true }).click()
  await expect(dialog.getByRole('heading', { name: target.title })).toBeVisible()
  await relationsTab.click()
  await expect(dialog.getByRole('button', { name: source.title, exact: true })).toBeVisible()
  await dialog.getByRole('button', { name: '解除关联', exact: true }).click()
  const unlinkButton = dialog.getByRole('button', { name: '确认解除关联', exact: true })
  await expect(unlinkButton).toBeDisabled()
  await dialog.getByLabel('解除关联理由').fill(' 排查确认是独立故障 ')
  await unlinkButton.click()
  await expect(dialog.getByText('暂无关联事件', { exact: true })).toBeVisible()
  await timelineTab.click()
  await expect(dialog.getByText('已记录解除关联')).toBeVisible()
})
