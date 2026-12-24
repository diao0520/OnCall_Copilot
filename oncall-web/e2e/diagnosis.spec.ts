import { mockSession } from './auth'
import { test, expect, type Page } from '@playwright/test'
import { pickOption, pickOptionAt } from './ui'
const incident = {
  incidentId: 'diag-incident',
  title: '订单连接池异常',
  severity: 'SEV2',
  status: 'OPEN',
  service: 'order-service',
  environment: 'dev',
  cluster: 'local',
  namespace: null,
  alertCount: 5,
  version: 7,
  assigneeId: null,
  firstOccurredAt: '2026-10-31T01:00:00Z',
  lastObservedAt: '2026-10-31T01:15:00Z',
}
const snapshot = { incident, alerts: [], totalAlerts: 5, includedAlerts: 5, truncated: false }
const report = {
  summary: '订单服务发生连接池等待，需要人工核查',
  possibleCauses: [
    {
      title: '连接池资源不足',
      confidenceLabel: 'MEDIUM',
      reasoningSummary: '尚未确认，需要实时证据。',
      supportingEvidenceIds: ['chunk-1'],
    },
  ],
  troubleshootingSteps: [
    {
      order: 1,
      action: '人工检查活跃连接数',
      expectedObservation: '确认是否接近上限',
      riskLevel: 'LOW',
    },
  ],
  knowledgeSources: [
    {
      documentId: 'doc-1',
      versionId: 'version-1',
      chunkId: 'chunk-1',
      title: '连接池排查手册',
      startLine: 2,
      endLine: 6,
    },
  ],
  limitations: ['未查询实时指标'],
}
function session(status = 'QUEUED') {
  return {
    sessionId: 'session-1',
    incidentId: incident.incidentId,
    status,
    stage: status,
    requestedBy: 'admin',
    createdAt: '2026-10-31T01:16:00Z',
    completedAt: null,
    errorCode: null,
    retryOf: null,
    attempt: 1,
    model: 'qwen3:1.7b',
    provider: 'LOCAL',
    promptVersion: 'diagnosis-v1',
    snapshot,
    evidence: [],
    report: status === 'COMPLETED' ? report : null,
    feedback: null as string | null,
    evidenceCurrent: true,
  }
}
async function open(page: Page) {
  await mockSession(page)
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill('admin')
  await page.getByLabel('密码', { exact: true }).fill('pass')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('button', { name: incident.title, exact: true }).click()
  await page.getByRole('button', { name: 'AI 诊断', exact: true }).click()
}
test('手动触发与SSE恢复进度，刷新保留历史并保存反馈', async ({ page }) => {
  let current = session(),
    created = false,
    postCount = 0,
    streams = 0
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url()),
      path = url.pathname
    let data: unknown
    expect(req.headers().authorization).toBe('Bearer browser-test-session')
    if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    else if (path.endsWith('/events')) {
      streams++
      expect(req.method()).toBe('GET')
      if (streams === 1) current = { ...current, status: 'GENERATING' }
      else {
        expect(url.searchParams.get('after')).toBe('2')
        expect(req.headers()['last-event-id']).toBe('2')
        current = session('COMPLETED')
      }
      return route.fulfill({
        contentType: 'text/event-stream',
        body: `id: ${streams + 1}\nevent: progress\ndata: ${JSON.stringify({ sequence: streams + 1, status: current.status, stage: current.status, occurredAt: 'now' })}\n\n`,
      })
    } else if (path.endsWith('/feedback')) {
      expect(req.postDataJSON()).toEqual({ value: 'HELPFUL' })
      current = { ...current, feedback: 'HELPFUL' }
      data = current
    } else if (path.endsWith('/diagnoses') && req.method() === 'POST') {
      postCount++
      created = true
      expect(req.postDataJSON()).toEqual({ expectedVersion: 7 })
      expect(req.headers()['idempotency-key']).toBeTruthy()
      data = current
    } else if (path.endsWith('/diagnoses')) data = created ? [current] : []
    else if (path.endsWith('/diagnoses/session-1')) data = current
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await expect(page.getByText('将使用 5 条告警', { exact: false })).toBeVisible()
  expect(postCount).toBe(0)
  await page.getByRole('button', { name: '开始诊断', exact: true }).click()
  await expect(page.getByText(report.summary, { exact: true })).toBeVisible()
  expect(streams).toBeGreaterThanOrEqual(2)
  expect(postCount).toBe(1)
  await expect(page.getByText('可能原因 · 尚未确认', { exact: true })).toBeVisible()
  await expect(page.getByText('连接池排查手册', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '有帮助', exact: true }).click()
  await expect(page.getByRole('button', { name: '有帮助', exact: true })).toHaveAttribute(
    'aria-pressed',
    'true',
  )
  await page.screenshot({ path: 'test-results/diagnosis-report.png', fullPage: true })
  await page.reload()
  await open(page)
  await expect(page.getByText(report.summary, { exact: true })).toBeVisible()
  expect(postCount).toBe(1)
})
test('诊断草稿提交工单责任人并从待审批状态直达对应工单页', async ({ page }) => {
  const waiting = { ...session('WAITING_APPROVAL'), stage: 'APPROVAL_GATE', report }
  let submitted = false
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname
    let data: unknown
    if (path.endsWith('/ticket-capabilities')) {
      data = {
        canRequest: true,
        canApprove: true,
        canExecute: true,
        canAssign: true,
        services: [incident.service],
        environments: [incident.environment],
        assignees: ['operator'],
      }
    } else if (path.endsWith('/auth/me')) data = { username: 'admin' }
    else if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    else if (path.endsWith('/diagnoses') && req.method() === 'POST') {
      expect(req.postDataJSON()).toEqual({
        expectedVersion: incident.version,
        approvalAssigneeId: 'operator',
      })
      expect(req.headers()['idempotency-key']).toBeTruthy()
      submitted = true
      data = session()
    } else if (path.endsWith('/diagnoses')) data = submitted ? [waiting] : []
    else if (path.endsWith('/diagnoses/session-1')) data = submitted ? waiting : session()
    else if (path.endsWith('/events')) {
      return route.fulfill({
        contentType: 'text/event-stream',
        body:
          'id: 1\nevent: progress\ndata: ' +
          JSON.stringify({
            sequence: 1,
            status: waiting.status,
            stage: waiting.stage,
            occurredAt: '2026-12-07T02:00:00Z',
          }) +
          '\n\n',
      })
    } else if (path.endsWith('/approvals')) {
      expect(url.searchParams.get('incidentId')).toBe(incident.incidentId)
      expect(req.method()).toBe('GET')
      data = submitted
        ? [
            {
              approvalId: 'approval-graph-1',
              incidentId: incident.incidentId,
              sessionId: waiting.sessionId,
              requestedBy: 'admin',
              status: 'PENDING',
              version: 0,
              expiresAt: '2099-01-01T00:00:00Z',
              originalPayload: {
                title: '诊断建议工单',
                solutionProposal: '人工核查连接池指标',
                assigneeId: 'operator',
              },
            },
          ]
        : []
    } else if (path.endsWith('/work-orders')) data = []
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/steps')) data = null
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })

  await open(page)
  await pickOption(page, '工单责任人（可选，提交诊断建议供人工审批）', 'operator')
  await page.getByRole('button', { name: '开始诊断', exact: true }).click()
  const approvalsLink = page.getByRole('link', { name: '查看工单审批' })
  await expect(approvalsLink).toBeVisible()
  expect(submitted).toBe(true)
  await approvalsLink.click()
  await expect(page).toHaveURL(new RegExp('#/incidents/' + incident.incidentId + '/tickets$'))
  const panel = page.getByRole('region', { name: '人工审批与工单' })
  await expect(panel.getByRole('button', { name: '诊断建议工单 待审批 · admin' })).toBeVisible()
})
test('网络失败重试保留幂等键，报告标记只按纯文本呈现', async ({ page }) => {
  const keys: string[] = []
  const safeReport = { ...report, summary: '<img src=x onerror="window.diagnosisExecuted=true">' }
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    let data: unknown
    if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnoses') && req.method() === 'POST') {
      keys.push(req.headers()['idempotency-key'] ?? '')
      if (keys.length === 1) return route.abort('failed')
      data = { ...session('COMPLETED'), report: safeReport }
    } else if (path.endsWith('/diagnoses')) data = []
    else if (path.endsWith('/diagnoses/session-1'))
      data = { ...session('COMPLETED'), report: safeReport }
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await page.getByRole('button', { name: '开始诊断', exact: true }).click()
  await expect(page.getByRole('button', { name: '重试提交', exact: true })).toBeEnabled()
  await page.getByRole('button', { name: '重试提交', exact: true }).click()
  await expect(page.getByText(safeReport.summary, { exact: true })).toBeVisible()
  expect(keys).toHaveLength(2)
  expect(keys[0]).toBe(keys[1])
  expect(await page.evaluate(() => Reflect.get(window, 'diagnosisExecuted'))).toBeUndefined()
  await expect(page.getByRole('button', { name: '检测模型连接' })).toHaveCount(0)
})

test('版本冲突刷新上下文，失败重试创建新任务且可取消', async ({ page }) => {
  const old = { ...session('FAILED'), errorCode: 'LLM_UNAVAILABLE' }
  let current = old,
    attempts = 0,
    version = 7,
    created = false
  const keys: string[] = []
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    let data: unknown
    if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    if (path.endsWith('/diagnosis-preview'))
      data = { ...snapshot, incident: { ...incident, version } }
    else if (path.endsWith('/diagnoses') && req.method() === 'POST') {
      attempts++
      keys.push(req.headers()['idempotency-key'] ?? '')
      if (attempts === 1) {
        version = 8
        return route.fulfill({
          status: 409,
          json: { code: 'INCIDENT_VERSION_CONFLICT', message: '事件已更新' },
        })
      }
      expect(req.postDataJSON()).toEqual({ expectedVersion: 8, retryOf: 'session-1' })
      created = true
      current = {
        ...session(),
        sessionId: 'session-2',
        retryOf: 'session-1',
        attempt: 2,
        errorCode: null,
      }
      data = current
    } else if (path.endsWith('/cancel')) {
      current = { ...current, status: 'CANCELLED' }
      data = current
    } else if (path.endsWith('/events'))
      return route.fulfill({ contentType: 'text/event-stream', body: ': heartbeat\n\n' })
    else if (path.endsWith('/diagnoses')) data = created ? [current, old] : [old]
    else if (path.endsWith('/diagnoses/session-1')) data = old
    else if (path.endsWith('/diagnoses/session-2')) data = current
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await expect(page.getByText('LLM_UNAVAILABLE', { exact: false })).toBeVisible()
  await page.getByRole('button', { name: '重新诊断', exact: true }).click()
  await expect(
    page.getByText('事件或诊断状态已变化，已刷新上下文。请核对后重新操作。'),
  ).toBeVisible()
  await expect(page.getByText('Incident 版本 8', { exact: false })).toBeVisible()
  await page.getByRole('button', { name: '重新诊断', exact: true }).click()
  await expect(page.getByRole('button', { name: '取消诊断', exact: true })).toBeVisible()
  expect(keys[0]).not.toBe(keys[1])
  await page.getByRole('button', { name: '取消诊断', exact: true }).click()
  await expect(page.getByRole('button', { name: '取消诊断', exact: true })).toHaveCount(0)
  await expect(page.locator('.diagnosis-state strong')).toHaveText('已取消')
})

test('FR-025 仅链接当前报告的工具证据和知识引文', async ({ page }) => {
  const fact = {
    evidenceId: 'evidence-1',
    sourceType: 'METRIC_OBSERVATION',
    origin: 'REAL_LOCAL',
    service: 'order-service',
    name: 'active_connections',
    value: '42',
    unit: 'connections',
    queryStartAt: '2026-10-31T01:00:00Z',
    queryEndAt: '2026-10-31T01:15:00Z',
    observedAt: '2026-10-31T02:30:00Z',
  }
  const step = report.troubleshootingSteps[0]!
  const current = {
    ...session('PARTIAL'),
    errorCode: 'DIAGNOSIS_EVIDENCE_INSUFFICIENT',
    report: {
      ...report,
      confirmedFacts: [fact, { ...fact, evidenceId: 'other-evidence', name: 'idle_connections' }],
      missingEvidence: ['缺少同窗口的连接池配置'],
      possibleCauses: report.possibleCauses.map((cause) => ({
        ...cause,
        evidenceSupport: '活跃连接数支持继续排查',
      })),
      troubleshootingSteps: [
        { ...step, knowledgeCitation: { chunkId: 'chunk-1', quote: '核对连接数和上限' } },
        {
          ...step,
          order: 2,
          knowledgeCitation: { chunkId: 'other-chunk', quote: '检查空闲连接数' },
        },
      ],
      toolSources: [{ ...fact, toolCallId: 'call-1', summary: '连接数查询结果（当前快照）' }],
    },
  }
  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    let data: unknown
    if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnoses')) data = [current]
    else if (path.endsWith('/diagnoses/session-1')) data = current
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await expect(page.getByRole('heading', { name: '已确认事实' })).toBeVisible()
  await expect(page.getByText('已有可参考的 Runbook，现有证据仍不足以确认根因。')).toBeVisible()
  await expect(page.getByText('缺少同窗口的连接池配置')).toBeVisible()
  await expect(page.getByText('活跃连接数支持继续排查')).toBeVisible()
  await expect(page.getByText('检查空闲连接数', { exact: true })).toBeVisible()

  await page.locator('summary').filter({ hasText: 'idle_connections' }).click()
  await expect(page.getByText('证据 other-evidence', { exact: true })).toBeVisible()
  await expect(page.getByRole('link', { name: '查看工具证据来源' })).toHaveCount(0)
  const metric = page.locator('details').filter({ hasText: 'active_connections' })
  await metric.locator('summary').click()
  const queryTimes = metric.getByText('请求查询窗口').locator('time')
  await expect(queryTimes.nth(0)).toHaveAttribute('datetime', fact.queryStartAt)
  await expect(queryTimes.nth(1)).toHaveAttribute('datetime', fact.queryEndAt)
  const observedTime = metric.getByText('实际观测时间').locator('time')
  await expect(observedTime).toBeVisible()
  await expect(observedTime).toHaveAttribute('datetime', fact.observedAt)
  await page.getByRole('link', { name: '查看工具证据来源' }).click()
  await expect(page.locator(':target')).toContainText('连接数查询结果（当前快照）')

  await expect(page.getByText('核对连接数和上限', { exact: true })).toBeVisible()
  const knowledgeLink = page.getByRole('link', { name: '查看知识来源' })
  await expect(knowledgeLink).toHaveCount(1)
  await knowledgeLink.click()
  await expect(page.locator(':target')).toContainText('切片 chunk-1')
})

test('知识撤回隐藏报告，移动端诊断不产生横向溢出', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  const revoked = {
    ...session('PARTIAL'),
    report: null,
    evidenceCurrent: false,
    errorCode: 'DIAGNOSIS_EVIDENCE_REVOKED',
  }
  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    let data: unknown
    if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnoses')) data = [revoked]
    else if (path.endsWith('/diagnoses/session-1')) data = revoked
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await expect(
    page.getByText('本次诊断输入证据已撤回、过期或不再有权访问，原报告已停止展示，请重新诊断。'),
  ).toBeVisible()
  await expect(page.getByText(report.summary, { exact: true })).toHaveCount(0)
  expect(
    await page.locator('.diagnosis-panel').evaluate((el) => el.scrollWidth <= el.clientWidth),
  ).toBe(true)
  await page.screenshot({ path: 'test-results/diagnosis-mobile.png', fullPage: true })
})

for (const deniedStatus of [403, 404, 401]) {
  test(`权限失效 ${deniedStatus} 后刷新清除历史报告和上下文`, async ({ page }) => {
    let denied = false
    const current = session('COMPLETED')
    await page.route('**/api/v1/**', async (route) => {
      const path = new URL(route.request().url()).pathname
      let data: unknown
      if (path.endsWith('/diagnosis-model'))
        return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
      if (
        denied &&
        (path.endsWith('/diagnoses') ||
          path.endsWith('/diagnosis-preview') ||
          path.includes('/diagnoses/'))
      )
        return route.fulfill({
          status: deniedStatus,
          json: { code: 'ACCESS_REVOKED', message: '诊断访问权限已失效' },
        })
      if (path.endsWith('/diagnosis-preview')) data = snapshot
      else if (path.endsWith('/diagnoses')) data = [current]
      else if (path.endsWith('/diagnoses/session-1')) data = current
      else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
        data = { items: [], total: 0, page: 1, size: 20 }
      else if (path.endsWith('/' + incident.incidentId)) data = incident
      else data = { items: [incident], total: 1, page: 1, size: 20 }
      await route.fulfill({ json: { code: 'OK', data } })
    })
    await open(page)
    await expect(page.getByText(report.summary, { exact: true })).toBeVisible()
    denied = true
    await page.getByRole('button', { name: '刷新诊断', exact: true }).click()
    await expect(page.getByText(report.summary, { exact: true })).toHaveCount(0)
    await expect(page.getByText('诊断前上下文', { exact: true })).toHaveCount(0)
    await expect(page.getByLabel('历史诊断记录', { exact: true })).toHaveCount(0)
    if (deniedStatus === 401)
      await expect(page.getByRole('button', { name: '登录工作台' })).toBeVisible()
    else await expect(page.getByText('诊断访问权限已失效', { exact: true })).toBeVisible()
  })
}

test('选择历史先隐藏缓存，慢响应不能覆盖后来选定的报告', async ({ page }) => {
  const newest = {
    ...session('COMPLETED'),
    sessionId: 'new-session',
    createdAt: '2026-10-31T01:20:00Z',
    report: { ...report, summary: '最新报告' },
  }
  const older = {
    ...session('COMPLETED'),
    sessionId: 'old-session',
    report: { ...report, summary: '旧诊断敏感内容' },
  }
  let release: (() => void) | undefined,
    denyOld = false
  await page.route('**/api/v1/**', async (route) => {
    const path = new URL(route.request().url()).pathname
    let data: unknown
    if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/diagnoses')) data = [newest, older]
    else if (path.endsWith('/diagnoses/new-session')) data = newest
    else if (path.endsWith('/diagnoses/old-session')) {
      if (denyOld)
        return route.fulfill({
          status: 403,
          json: { code: 'FORBIDDEN', message: '旧诊断已无权访问' },
        })
      await new Promise<void>((resolve) => {
        release = resolve
      })
      data = older
    } else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await expect(page.getByText('最新报告', { exact: true })).toBeVisible()
  await pickOptionAt(page, '历史诊断记录', 1)
  await expect(page.getByText('正在重新校验本次诊断的访问权限…')).toBeVisible()
  await expect(page.getByText('旧诊断敏感内容', { exact: true })).toHaveCount(0)
  await expect(page.getByText('最新报告', { exact: true })).toHaveCount(0)
  await pickOptionAt(page, '历史诊断记录', 0)
  await expect(page.getByText('最新报告', { exact: true })).toBeVisible()
  await expect.poll(() => typeof release).toBe('function')
  release!()
  await expect(page.getByText('旧诊断敏感内容', { exact: true })).toHaveCount(0)
  denyOld = true
  await pickOptionAt(page, '历史诊断记录', 1)
  await expect(page.getByText('旧诊断已无权访问', { exact: true })).toBeVisible()
  await expect(page.getByText('最新报告', { exact: true })).toHaveCount(0)
  await expect(page.getByLabel('历史诊断记录', { exact: true })).toHaveCount(0)
})

test('FR-036 人工更正候选根因后保留原结论与修正历史', async ({ page }) => {
  const correctedReport = {
    ...report,
    possibleCauses: [
      {
        title: '连接池资源不足',
        confidenceLabel: 'MEDIUM',
        reasoningSummary: '尚未确认，需要实时证据。',
        supportingEvidenceIds: ['chunk-1'],
        hypothesisId: 'H1',
      },
    ],
  }
  let current: Record<string, unknown> = {
    ...session('COMPLETED'),
    report: correctedReport,
    feedback: null,
    evidenceCurrent: true,
  }
  let payload: unknown
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request()
    const path = new URL(req.url()).pathname
    let data: unknown
    if (path.endsWith('/diagnosis-model'))
      return route.fulfill({ status: 403, json: { code: 'FORBIDDEN' } })
    if (path.endsWith('/diagnosis-preview')) data = snapshot
    else if (path.endsWith('/feedback')) {
      payload = req.postDataJSON()
      current = {
        ...current,
        feedback: 'INACCURATE',
        feedbackCandidateId: 'H1',
        feedbackReason: '慢查询日志显示锁等待',
        confirmedRootCause: '数据库慢查询',
        originalRootCause: 'H1 连接池资源不足',
        correctedBy: 'admin',
        correctedAt: '2026-10-31T01:25:00Z',
        feedbackRevisions: [
          {
            revisionNo: 1,
            userId: 'admin',
            feedbackValue: 'INACCURATE',
            candidateId: 'H1',
            confirmedRootCause: '数据库慢查询',
            reason: '慢查询日志显示锁等待',
            originalRootCause: 'H1 连接池资源不足',
            createdAt: '2026-10-31T01:25:00Z',
          },
        ],
      }
      data = current
    } else if (path.endsWith('/diagnoses')) data = [current]
    else if (path.endsWith('/diagnoses/session-1')) data = current
    else if (path.endsWith('/timeline') || path.endsWith('/alerts'))
      data = { items: [], total: 0, page: 1, size: 20 }
    else if (path.endsWith('/' + incident.incidentId)) data = incident
    else data = { items: [incident], total: 1, page: 1, size: 20 }
    await route.fulfill({ json: { code: 'OK', data } })
  })
  await open(page)
  await expect(page.getByText('可能原因 · 尚未确认', { exact: true })).toBeVisible()
  await page.getByRole('button', { name: '不准确', exact: true }).click()
  await expect(page.getByText('更正候选根因并确认最终根因', { exact: true })).toBeVisible()
  await pickOption(page, '候选原因（可选）', 'H1')
  await page.getByLabel('人工确认的最终根因').fill('数据库慢查询')
  await page.getByLabel('修正说明（可选）').fill('慢查询日志显示锁等待')
  await page.getByRole('button', { name: '提交修正', exact: true }).click()
  await expect
    .poll(() => payload)
    .toEqual({
      value: 'INACCURATE',
      candidateId: 'H1',
      reason: '慢查询日志显示锁等待',
      confirmedRootCause: '数据库慢查询',
    })
  await expect(page.getByText('人工确认的最终根因', { exact: true })).toBeVisible()
  await expect(page.getByText('数据库慢查询', { exact: true })).toBeVisible()
  await expect(page.getByText('模型原结论（保留，不被覆盖）', { exact: true })).toBeVisible()
  await expect(page.getByText('H1 连接池资源不足', { exact: false }).first()).toBeVisible()
  await expect(page.getByText(/修正人 admin/)).toBeVisible()
  await expect(page.getByText('修正历史（1）', { exact: true })).toBeVisible()
})
