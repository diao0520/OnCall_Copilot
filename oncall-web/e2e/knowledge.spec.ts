import { defaultProfile, mockSession } from './auth'
import { expect, test } from '@playwright/test'
import { pickOption, selectBox, expectSelected } from './ui'
const document = {
  docId: 'kb-test-document',
  title: '连接池排查手册',
  docType: 'RUNBOOK',
  service: 'order-service',
  environment: 'dev',
  component: 'mysql',
  tags: ['连接池'],
  ownerId: 'admin',
  visibility: 'SCOPE',
  deprecated: false,
  version: 0,
  activeVersionId: null as string | null,
  latestVersionId: 'version-1',
  indexKind: 'KEYWORD_V1',
  embeddingStatus: 'NOT_CONFIGURED',
  versions: [
    {
      versionId: 'version-1',
      versionNo: 1,
      status: 'CHUNKED',
      reviewStatus: 'DRAFT',
      chunkCount: 1,
      contentSha256: 'a'.repeat(64),
      createdAt: '2026-10-30T04:00:00Z',
    },
  ],
}
const chunk = {
  chunkId: 'chunk-1',
  versionId: 'version-1',
  chunkNo: 1,
  sectionTitle: '连接池',
  startLine: 1,
  endLine: 3,
  textContent: '# 连接池\nHikariPool <script>alert(1)</script>\n排查连接占用',
  textSha256: 'b'.repeat(64),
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
test('upload, inspect escaped chunks, publish with optimistic version and preview citations', async ({
  page,
}) => {
  let uploaded = false,
    published = false
  let uploadBody: Record<string, unknown> | undefined
  let publishBody: unknown
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      url = new URL(req.url())
    let data: unknown = { items: [], total: 0, page: 1, size: 20 }
    if (url.pathname === '/api/v1/knowledge/documents' && req.method() === 'POST') {
      expect(req.headers()['x-oncall-client']).toBe('web')
      expect(req.headers()['content-type']).toContain('multipart/form-data; boundary=')
      const form = await new Response(req.postDataBuffer(), {
        headers: { 'Content-Type': req.headers()['content-type']! },
      }).formData()
      uploadBody = JSON.parse(await (form.get('metadata') as Blob).text())
      expect(await (form.get('file') as File).text()).toBe(chunk.textContent)
      uploaded = true
      data = { docId: document.docId, versionId: 'version-1', taskId: 'task-1' }
    } else if (url.pathname.endsWith('/publish')) {
      publishBody = req.postDataJSON()
      published = true
      data = null
    } else if (url.pathname.endsWith('/chunks')) data = [chunk]
    else if (url.pathname === '/api/v1/knowledge/search') {
      expect(req.postDataJSON()).toEqual({
        query: 'HikariPool',
        service: 'order-service',
        environment: 'dev',
        limit: 5,
        strategy: 'KEYWORD',
        allowFallback: true,
      })
      data = {
        strategy: 'KEYWORD_V1',
        embeddingStatus: 'NOT_CONFIGURED',
        items: published
          ? [{ ...chunk, docId: document.docId, title: document.title, versionNo: 1, score: 1 }]
          : [],
      }
    } else if (url.pathname.endsWith('/' + document.docId))
      data = {
        ...document,
        version: published ? 1 : 0,
        activeVersionId: published ? 'version-1' : null,
        versions: document.versions.map((v) => ({
          ...v,
          reviewStatus: published ? 'PUBLISHED' : 'DRAFT',
        })),
      }
    else if (url.pathname === '/api/v1/knowledge/documents')
      data = { items: uploaded ? [document] : [], total: uploaded ? 1 : 0, page: 1, size: 20 }
    await route.fulfill({
      status: req.method() === 'POST' && url.pathname === '/api/v1/knowledge/documents' ? 202 : 200,
      json: { code: 'OK', data },
    })
  })
  await login(page)
  await page.getByRole('button', { name: '＋ 上传知识文档', exact: true }).click()
  let dialog = page.getByRole('dialog')
  await dialog.getByLabel('文档标题').fill(document.title)
  await dialog.getByLabel('所属服务').fill('order-service')
  await dialog.getByLabel('组件', { exact: true }).fill('mysql')
  await dialog.getByLabel('知识文档文件').setInputFiles({
    name: 'pool.md',
    mimeType: 'text/markdown',
    buffer: Buffer.from(chunk.textContent),
  })
  await dialog.getByRole('button', { name: '提交并切片' }).click()
  dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('heading', { name: '知识文档详情' })).toBeVisible()
  await expect(dialog.locator('pre')).toHaveText(chunk.textContent)
  expect(await dialog.locator('script').count()).toBe(0)
  await dialog.getByRole('button', { name: '审核并发布此版本' }).click()
  await expect(dialog.getByText('该版本已审核发布，可参与关键词检索')).toBeVisible()
  expect(publishBody).toEqual({ versionId: 'version-1', expectedVersion: 0 })
  expect(uploadBody).toMatchObject({
    filename: 'pool.md',
    content: '',
    title: document.title,
    visibility: 'SCOPE',
  })
  await page.keyboard.press('Escape')
  await page.getByLabel('检索关键词').fill('HikariPool')
  await page.getByLabel('检索服务').fill('order-service')
  await page.getByRole('button', { name: '检索知识', exact: true }).click()
  await expect(page.getByText('引用：version-1 / chunk-1')).toBeVisible()
  await expect(page.getByText('排名是检索相关性排序，不是根因概率或 AI 置信度。')).toBeVisible()
  await page.screenshot({ path: 'test-results/knowledge-workspace.png', fullPage: true })
})
test('operator has read-only controls and mobile view has no overflow', async ({ page }) => {
  await page.setViewportSize({ width: 390, height: 844 })
  await page.route('**/api/v1/**', (route) => {
    const path = new URL(route.request().url()).pathname
    const data = path.endsWith('/' + document.docId)
      ? document
      : path.endsWith('/chunks')
        ? [chunk]
        : {
            items: path.includes('knowledge') ? [document] : [],
            total: path.includes('knowledge') ? 1 : 0,
            page: 1,
            size: 20,
          }
    return route.fulfill({ json: { code: 'OK', data } })
  })
  // 只读账号没有 `knowledge:write` / `knowledge:evaluate` 按钮权限，写操作与评测入口必须整体消失。
  await login(page, 'operator', {
    ...defaultProfile,
    username: 'operator',
    roles: ['ONCALL'],
    permissions: defaultProfile.permissions.filter(
      (item) => item !== 'knowledge:write' && item !== 'knowledge:evaluate',
    ),
  })
  await expect(page.getByRole('button', { name: '＋ 上传知识文档' })).toHaveCount(0)
  await expect(page.getByRole('heading', { name: '离线检索评测', exact: true })).toHaveCount(0)
  await page.getByRole('button', { name: document.title, exact: true }).click()
  const dialog = page.getByRole('dialog')
  await expect(dialog.getByRole('button', { name: '审核并发布此版本' })).toHaveCount(0)
  await expect(dialog.getByRole('button', { name: '删除文档', exact: true })).toHaveCount(0)
  await page.keyboard.press('Escape')
  expect(
    await page.evaluate(() => globalThis.document.documentElement.scrollWidth),
  ).toBeLessThanOrEqual(390)
})

test('configured vectors have independent indexing state and hybrid fallback is explicit', async ({
  page,
}) => {
  let indexed = false,
    polls = 0
  let indexBody: unknown, searchBody: unknown
  await page.route('**/api/v1/**', async (route) => {
    const req = route.request(),
      path = new URL(req.url()).pathname
    let data: unknown = { items: [], total: 0, page: 1, size: 20 }
    if (path === '/api/v1/knowledge/retrieval-capabilities')
      data = {
        vectorEnabled: true,
        defaultStrategy: 'HYBRID',
        availableStrategies: ['KEYWORD', 'DENSE', 'HYBRID'],
        embeddingModel: 'test-embedding-model',
        dimension: 3,
        modelRevision: 'fixture-v1',
        collection: 'test_collection',
      }
    else if (path.endsWith('/vector-index') && req.method() === 'POST') {
      indexBody = req.postDataJSON()
      indexed = true
      expect(req.headers()['x-oncall-client']).toBe('web')
      data = {
        indexId: 'index-1',
        docId: document.docId,
        versionId: 'version-1',
        status: 'PENDING',
        profileId: 'profile-1',
      }
    } else if (path === '/api/v1/knowledge/vector-indexes/index-1')
      data = {
        indexId: 'index-1',
        docId: document.docId,
        versionId: 'version-1',
        status: ++polls > 1 ? 'READY' : 'INDEXING',
        chunkCount: 1,
      }
    else if (path.endsWith('/chunks')) data = [chunk]
    else if (path.endsWith('/' + document.docId)) data = { ...document, version: indexed ? 1 : 0 }
    else if (path === '/api/v1/knowledge/documents')
      data = { items: [document], total: 1, page: 1, size: 20 }
    else if (path === '/api/v1/knowledge/search') {
      searchBody = req.postDataJSON()
      data = {
        strategy: 'BM25_V1',
        embeddingStatus: 'UNAVAILABLE',
        requestedStrategy: 'HYBRID',
        degraded: true,
        degradedReason: 'VECTOR_SERVICE_UNAVAILABLE',
        items: [
          {
            ...chunk,
            docId: document.docId,
            title: document.title,
            versionNo: 1,
            score: 1,
            keywordRank: 1,
          },
        ],
      }
    }
    await route.fulfill({
      status: path.endsWith('/vector-index') && req.method() === 'POST' ? 202 : 200,
      json: { code: 'OK', data },
    })
  })
  await login(page)
  await page.getByRole('button', { name: document.title, exact: true }).click()
  const dialog = page.getByRole('dialog')
  await dialog.getByRole('button', { name: '建立向量索引', exact: true }).click()
  await expect(dialog.getByText('向量索引就绪', { exact: false })).toBeVisible()
  expect(indexBody).toEqual({ versionId: 'version-1', expectedVersion: 0 })
  await expect(selectBox(dialog, '查看版本')).toContainText('切片完成')
  await expect(dialog.getByText('待审核', { exact: false })).not.toHaveCount(0)
  await page.keyboard.press('Escape')
  await pickOption(page, '检索策略', '混合 RRF')
  await page.getByLabel('检索关键词').fill('HikariPool')
  await page.getByLabel('检索服务').fill('order-service')
  await page.getByRole('button', { name: '检索知识', exact: true }).click()
  await expect(page.getByText(/本次已降级为 BM25 稀疏检索.*向量路径暂不可用/)).toBeVisible()
  expect(searchBody).toMatchObject({ strategy: 'HYBRID', allowFallback: true })
  await expect(page.getByText('引用：version-1 / chunk-1')).toBeVisible()
})

test('missing capability API keeps keyword available and vector controls disabled', async ({
  page,
}) => {
  await page.route('**/api/v1/**', (route) => {
    const path = new URL(route.request().url()).pathname
    if (path === '/api/v1/knowledge/retrieval-capabilities')
      return route.fulfill({ status: 404, json: { code: 'NOT_FOUND', message: 'missing' } })
    return route.fulfill({ json: { code: 'OK', data: { items: [], total: 0, page: 1, size: 20 } } })
  })
  await login(page)
  await expectSelected(page, '检索策略', '关键词')
  await selectBox(page, '检索策略').click()
  const options = page.locator('.el-select-dropdown:visible').getByRole('option')
  await expect(options.filter({ hasText: '向量语义' })).toHaveClass(/is-disabled/)
  await expect(options.filter({ hasText: '混合 RRF' })).toHaveClass(/is-disabled/)
  await page.keyboard.press('Escape')
  await expect(page.getByText('检索能力暂不可读取，当前仅使用关键词。')).toBeVisible()
})

for (const extension of ['txt', 'pdf', 'docx']) {
  test(`uploads ${extension.toUpperCase()} bytes and exposes BM25 without embeddings`, async ({
    page,
  }) => {
    let uploaded = false
    await page.route('**/api/v1/**', async (route) => {
      const req = route.request()
      const path = new URL(req.url()).pathname
      let data: unknown = { items: [], total: 0, page: 1, size: 20 }
      if (path.endsWith('/retrieval-capabilities')) {
        data = {
          vectorEnabled: false,
          defaultStrategy: 'KEYWORD',
          availableStrategies: ['KEYWORD', 'BM25', 'SPARSE'],
        }
      } else if (path === '/api/v1/knowledge/documents' && req.method() === 'POST') {
        const form = await new Response(req.postDataBuffer(), {
          headers: { 'Content-Type': req.headers()['content-type']! },
        }).formData()
        const file = form.get('file') as File
        expect(file.name).toBe('runbook.' + extension)
        expect(Buffer.from(await file.arrayBuffer())).toEqual(Buffer.from([0, 1, 2, 255]))
        expect(JSON.parse(await (form.get('metadata') as Blob).text())).toMatchObject({
          title: 'Runbook',
          filename: 'runbook.' + extension,
          content: '',
        })
        uploaded = true
        data = { docId: document.docId, versionId: 'version-1', taskId: 'task-1' }
      } else if (path.endsWith('/' + document.docId)) data = document
      else if (path.endsWith('/search')) {
        expect(req.postDataJSON().strategy).toBe('BM25')
        data = { strategy: 'BM25_V1', embeddingStatus: 'NOT_CONFIGURED', items: [] }
      }
      await route.fulfill({
        status: path === '/api/v1/knowledge/documents' && req.method() === 'POST' ? 202 : 200,
        json: { code: 'OK', data },
      })
    })
    await login(page)
    await pickOption(page, '检索策略', 'BM25 稀疏检索')
    await expect(page.getByText('无模型调用', { exact: true })).toBeVisible()
    await page.getByLabel('检索关键词').fill('connection pool')
    await page.getByLabel('检索服务').fill('order-service')
    await page.getByRole('button', { name: '检索知识', exact: true }).click()
    await expect(page.getByText('实际策略：BM25_V1')).toBeVisible()
    await page.getByRole('button', { name: '＋ 上传知识文档', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByLabel('文档标题').fill('Runbook')
    await dialog.getByLabel('所属服务').fill('order-service')
    await dialog.getByLabel('知识文档文件').setInputFiles({
      name: 'runbook.' + extension,
      mimeType: 'application/octet-stream',
      buffer: Buffer.from([0, 1, 2, 255]),
    })
    await dialog.getByRole('button', { name: '提交并切片' }).click()
    await expect(page.getByRole('heading', { name: '知识文档详情' })).toBeVisible()
    expect(uploaded).toBe(true)
  })
}
