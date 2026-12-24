import { defaultProfile, mockSession } from './auth'
import { expect, test } from '@playwright/test'
import { readFileSync } from 'node:fs'
import { pickOption } from './ui'

const runId = 'eval-run-1'
const run = {
  runId,
  datasetVersion: 'oncall-rag-v1',
  strategy: 'KEYWORD',
  topK: 5,
  rrfK: 60,
  status: 'COMPLETED',
  requestedBy: 'admin',
  gitCommit: 'abc1234',
  embeddingModel: null as string | null,
  embeddingDimension: null as number | null,
  indexType: null as string | null,
  hardware: null as string | null,
  startedAt: '2026-12-21T12:00:00Z',
  completedAt: '2026-12-21T12:00:01Z' as string | null,
  durationMs: 800 as number | null,
  errorCode: null as string | null,
  metrics: {
    totalCases: 57,
    answerableCases: 52,
    unanswerableCases: 5,
    passedCases: 56,
    failedCases: 1,
    recallAt5: 0.8,
    recallAt10: 0.9,
    mrrAt10: 0.964242,
    ndcgAt10: 0.881,
    recallAtK: 0.98,
    mrrAtK: 0.9,
    ndcgAtK: 0.87,
    p95LatencyMs: 3,
    noAnswerEmptyRate: 1,
    unanswerableNonEmptyRate: 0.2,
    generationQuality: 'NOT_EVALUATED',
    metricScope: 'RETRIEVAL_ONLY',
    targets: [
      { metric: 'Recall@5', comparator: '>=', target: 0.75, actual: 0.8, passed: true },
      { metric: 'Recall@10', comparator: '>=', target: 0.85, actual: 0.9, passed: true },
      {
        metric: 'TargetDocHitRate@topK',
        comparator: '>=',
        target: 0.8,
        actual: 0.98,
        passed: true,
      },
      {
        metric: 'UnanswerableNonEmptyRate',
        comparator: '<',
        target: 0.05,
        actual: 0.2,
        passed: false,
      },
    ],
  } as Record<string, unknown> | null,
  cases: [
    {
      caseId: 'q-001',
      query: 'MySQL 连接池耗尽如何排查',
      answerable: true,
      expectedDocIds: ['kb-doc-01'],
      actualDocIds: ['kb-doc-01', 'kb-doc-02'],
      candidates: [
        {
          rank: 1,
          docId: 'kb-doc-01',
          chunkId: 'chunk-01',
          title: '连接池排查手册',
          sectionTitle: '排查步骤',
          startLine: 1,
          endLine: 24,
          score: 3.1,
          keywordRank: 1,
          denseRank: null,
        },
      ],
      firstRelevantRank: 1,
      recallAtK: 1,
      reciprocalRank: 1,
      ndcgAtK: 1,
      latencyMs: 2,
      failureCode: null,
      passed: true,
    },
    {
      caseId: 'q-015',
      query: '数据库连接池耗尽怎么排查',
      answerable: true,
      expectedDocIds: ['kb-doc-09'],
      actualDocIds: ['kb-doc-07', 'kb-doc-11', 'kb-doc-12', 'kb-doc-13', 'kb-doc-14'],
      candidates: [
        {
          rank: 1,
          docId: 'kb-doc-07',
          chunkId: 'chunk-07',
          title: 'Redis 超时排查',
          sectionTitle: '超时',
          startLine: 1,
          endLine: 18,
          score: 2.4,
          keywordRank: 1,
          denseRank: null,
        },
        {
          rank: 2,
          docId: 'kb-doc-09',
          chunkId: 'chunk-09',
          title: '连接池耗尽',
          sectionTitle: '排查',
          startLine: 3,
          endLine: 22,
          score: 1.8,
          keywordRank: 2,
          denseRank: null,
        },
      ],
      firstRelevantRank: 2,
      recallAtK: 0,
      reciprocalRank: 0.5,
      ndcgAtK: 0.63,
      latencyMs: 2,
      failureCode: 'EXPECTED_DOC_BELOW_TOPK',
      passed: false,
    },
  ],
}

async function login(
  page: import('@playwright/test').Page,
  username = 'admin',
  profile: Record<string, unknown> = defaultProfile,
) {
  await mockSession(page)
  if (profile !== defaultProfile)
    await page.route('**/api/v1/auth/profile', (route) =>
      route.fulfill({ json: { data: profile } }),
    )
  await page.goto('/')
  await page.getByLabel('用户名', { exact: true }).fill(username)
  await page.getByLabel('密码', { exact: true }).fill('test-password')
  await page.getByRole('button', { name: '登录工作台' }).click()
  await page.getByRole('link', { name: /知识库/ }).click()
  await expect(page.getByRole('heading', { name: '知识库', exact: true })).toBeVisible()
}

test('admin runs an evaluation, inspects gate failures and exports all three formats', async ({
  page,
}) => {
  let gets = 0
  let postBody: unknown
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request()
    const url = new URL(req.url())
    const path = url.pathname
    if (path === '/api/v1/knowledge/evaluations' && req.method() === 'POST') {
      postBody = req.postDataJSON()
      expect(req.headers()['x-oncall-client']).toBe('web')
      expect(req.headers()['authorization']).toBe('Bearer browser-test-session')
      return route.fulfill({
        status: 202,
        json: { code: 'OK', data: { runId, status: 'QUEUED' } },
      })
    }
    if (path === '/api/v1/knowledge/evaluations/' + runId) {
      expect(req.headers()['authorization']).toBe('Bearer browser-test-session')
      const format = url.searchParams.get('format')
      if (format === 'markdown')
        return route.fulfill({
          status: 200,
          contentType: 'text/markdown; charset=utf-8',
          headers: { 'content-disposition': 'attachment; filename="rag-eval-' + runId + '.md"' },
          body: '# RAG 离线评测报告\n\n- 运行: ' + runId + '\n',
        })
      if (format === 'csv')
        return route.fulfill({
          status: 200,
          contentType: 'text/csv; charset=utf-8',
          headers: { 'content-disposition': 'attachment; filename="rag-eval-' + runId + '.csv"' },
          body: 'caseId,query,passed\nq-001,MySQL 连接池耗尽如何排查,true\n',
        })
      gets += 1
      expect(format).toBe('json')
      return route.fulfill({
        json: {
          code: 'OK',
          data:
            gets < 2
              ? {
                  ...run,
                  status: 'RUNNING',
                  metrics: null,
                  cases: [],
                  completedAt: null,
                  durationMs: null,
                }
              : run,
        },
      })
    }
    if (path === '/api/v1/knowledge/retrieval-capabilities')
      return route.fulfill({
        json: {
          code: 'OK',
          data: {
            vectorEnabled: false,
            defaultStrategy: 'KEYWORD',
            availableStrategies: ['KEYWORD', 'BM25', 'SPARSE'],
          },
        },
      })
    return route.fulfill({ json: { code: 'OK', data: { items: [], total: 0, page: 1, size: 20 } } })
  })
  await login(page)
  const panel = page.locator('.kb-evaluation')
  await expect(panel.getByRole('heading', { name: '离线检索评测', exact: true })).toBeVisible()
  await expect(panel.getByText('仅衡量检索命中质量', { exact: false })).toBeVisible()
  await pickOption(panel, '评测策略', 'BM25 稀疏检索')
  await panel.getByLabel('TopK', { exact: true }).fill('3')
  await panel.getByLabel('RRF k', { exact: true }).fill('30')
  await panel.getByLabel('数据集版本', { exact: true }).fill(' oncall-rag-v1 ')
  await panel.getByRole('button', { name: '开始评测', exact: true }).click()
  await expect(panel.getByText('已完成', { exact: true })).toBeVisible()
  await expect(panel.getByRole('button', { name: '开始评测', exact: true })).toBeEnabled()
  expect(postBody).toEqual({
    datasetVersion: 'oncall-rag-v1',
    strategy: 'BM25',
    topK: 3,
    rrfK: 30,
  })
  expect(gets).toBeGreaterThanOrEqual(2)
  expect(run.requestedBy).toBe('admin')
  const card = (name: string) => panel.locator('.kb-eval-metric').filter({ hasText: name })
  await expect(card('Recall@5').locator('strong')).toHaveText('0.800')
  await expect(card('MRR@10').locator('strong')).toHaveText('0.964')
  await expect(card('通过题数').locator('strong')).toHaveText('56 / 57')
  await expect(card('P95 时延').locator('strong')).toHaveText('3 ms')
  await expect(card('无答案题非空率').locator('strong')).toHaveText('20.0%')
  const gateRow = panel
    .locator('.el-table')
    .first()
    .locator('tbody tr')
    .filter({ hasText: 'UnanswerableNonEmptyRate' })
  await expect(gateRow).toContainText('未通过')
  await expect(panel.locator('h3', { hasText: '失败案例（1）' })).toBeVisible()
  const failedRow = panel
    .locator('.el-table')
    .nth(1)
    .locator('tbody tr')
    .filter({ hasText: 'q-015' })
  await expect(failedRow).toContainText('预期文档排在 TopK 之外')
  await expect(failedRow).toContainText('#1 kb-doc-07（k=1）')
  await expect(failedRow).toContainText('#2 kb-doc-09（k=2）')
  const [markdown] = await Promise.all([
    page.waitForEvent('download'),
    panel.getByRole('button', { name: '导出 Markdown' }).click(),
  ])
  expect(markdown.suggestedFilename()).toBe('rag-eval-' + runId + '.md')
  expect(readFileSync(await markdown.path(), 'utf8')).toContain('# RAG 离线评测报告')
  const [csv] = await Promise.all([
    page.waitForEvent('download'),
    panel.getByRole('button', { name: '导出 CSV' }).click(),
  ])
  expect(csv.suggestedFilename()).toBe('rag-eval-' + runId + '.csv')
  expect(readFileSync(await csv.path(), 'utf8')).toContain('q-001,MySQL 连接池耗尽如何排查,true')
  const [json] = await Promise.all([
    page.waitForEvent('download'),
    panel.getByRole('button', { name: '导出 JSON' }).click(),
  ])
  expect(json.suggestedFilename()).toBe('rag-eval-' + runId + '.json')
  const exported = JSON.parse(readFileSync(await json.path(), 'utf8')) as {
    runId: string
    status: string
    metrics: { recallAt5: number }
  }
  expect(exported).toMatchObject({ runId, status: 'COMPLETED', metrics: { recallAt5: 0.8 } })
  await page.screenshot({ path: 'test-results/knowledge-evaluation.png', fullPage: true })
})

test('vector evaluation failure is surfaced with the stable error code', async ({ page }) => {
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request()
    const path = new URL(req.url()).pathname
    if (path === '/api/v1/knowledge/evaluations' && req.method() === 'POST') {
      expect(req.postDataJSON()).toMatchObject({ strategy: 'DENSE', topK: 5, rrfK: 60 })
      return route.fulfill({
        status: 202,
        json: { code: 'OK', data: { runId: 'eval-run-2', status: 'QUEUED' } },
      })
    }
    if (path === '/api/v1/knowledge/evaluations/eval-run-2')
      return route.fulfill({
        json: {
          code: 'OK',
          data: {
            ...run,
            runId: 'eval-run-2',
            strategy: 'DENSE',
            status: 'FAILED',
            errorCode: 'VECTOR_NOT_CONFIGURED',
            metrics: null,
            cases: [],
            durationMs: 120,
          },
        },
      })
    return route.fulfill({ json: { code: 'OK', data: { items: [], total: 0, page: 1, size: 20 } } })
  })
  await login(page)
  const panel = page.locator('.kb-evaluation')
  await pickOption(panel, '评测策略', '向量语义')
  await panel.getByRole('button', { name: '开始评测', exact: true }).click()
  await expect(
    panel.getByText('向量检索未启用，DENSE/HYBRID 评测需先配置 Embedding 服务', { exact: true }),
  ).toBeVisible()
  await expect(panel.getByText('失败', { exact: true })).toBeVisible()
  await expect(panel.getByRole('button', { name: '导出 JSON' })).toHaveCount(0)
})

test('profile without knowledge:evaluate never renders the evaluation workspace', async ({
  page,
}) => {
  await page.route('**/api/v1/**', (route) =>
    route.fulfill({ json: { code: 'OK', data: { items: [], total: 0, page: 1, size: 20 } } }),
  )
  await login(page, 'operator', {
    ...defaultProfile,
    username: 'operator',
    roles: ['ONCALL'],
    permissions: defaultProfile.permissions.filter(
      (item) => item !== 'knowledge:write' && item !== 'knowledge:evaluate',
    ),
  })
  await expect(page.getByRole('heading', { name: '离线检索评测', exact: true })).toHaveCount(0)
  await expect(page.getByRole('button', { name: '开始评测', exact: true })).toHaveCount(0)
})
