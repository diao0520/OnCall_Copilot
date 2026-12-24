import { describe, expect, it } from 'vitest'
import {
  documentQuery,
  evaluationExportPath,
  evaluationFailureLabel,
  evaluationPayload,
  evaluationRunErrorLabel,
  evaluationTerminal,
  formatMetric,
  formatRate,
  validateKnowledgeFile,
  validateEvaluationForm,
  knowledgeUploadForm,
} from '@/api/knowledge'
import type { EvaluationFormInput } from '@/api/knowledge'
describe('Knowledge filter query', () => {
  it('encodes applied metadata and excludes empty filters', () => {
    const query = new URLSearchParams(
      documentQuery({
        page: 2,
        service: ' order-service ',
        environment: 'dev',
        docType: '',
        component: ' MySQL / pool ',
      }),
    )
    expect(query.get('page')).toBe('2')
    expect(query.get('size')).toBe('20')
    expect(query.get('service')).toBe('order-service')
    expect(query.get('component')).toBe('MySQL / pool')
    expect(query.has('docType')).toBe(false)
  })
})

describe('multi-format document intake', () => {
  it('accepts supported binary and UTF-8 file extensions with bounded size', () => {
    for (const name of ['runbook.md', 'runbook.TXT', 'runbook.PDF', 'runbook.docx'])
      expect(validateKnowledgeFile({ name, size: 10 * 1024 * 1024 })).toBe('')
    for (const name of [
      '../runbook.pdf',
      'dir/runbook.txt',
      'a..docx',
      'old.doc',
      'bad\\name.pdf',
      'bad\u0000.pdf',
    ])
      expect(validateKnowledgeFile({ name, size: 12 })).not.toBe('')
    expect(validateKnowledgeFile({ name: 'empty.txt', size: 0 })).not.toBe('')
    expect(validateKnowledgeFile({ name: 'large.pdf', size: 10 * 1024 * 1024 + 1 })).not.toBe('')
  })
  it('keeps the original file bytes separate from JSON metadata', async () => {
    const file = new File([new Uint8Array([0x25, 0x50, 0x44, 0x46])], 'runbook.pdf', {
      type: 'application/pdf',
    })
    const metadata = {
      title: 'Runbook',
      docType: 'RUNBOOK' as const,
      service: 'order-service',
      environment: 'dev',
      component: '',
      tags: [],
      visibility: 'SCOPE' as const,
      filename: file.name,
      content: '',
      versionRange: '',
      expectedVersion: 2,
    }
    const form = knowledgeUploadForm(file, metadata)
    expect(form.get('file')).toBe(file)
    const part = form.get('metadata') as Blob
    expect(part.type).toBe('application/json')
    expect(JSON.parse(await part.text())).toEqual(metadata)
  })
})

describe('knowledge retrieval evaluation helpers', () => {
  const valid: EvaluationFormInput = {
    strategy: 'KEYWORD',
    topK: 5,
    rrfK: 60,
    datasetVersion: 'oncall-rag-v1',
  }
  it('mirrors the backend RunRequest bounds and trims the dataset version on submit', () => {
    expect(validateEvaluationForm(valid)).toBe('')
    expect(evaluationPayload({ ...valid, datasetVersion: '  oncall-rag-v1  ' })).toEqual(valid)
    expect(validateEvaluationForm({ ...valid, topK: 0 })).toBe('TopK 需为 1–20 的整数')
    expect(validateEvaluationForm({ ...valid, topK: 21 })).toBe('TopK 需为 1–20 的整数')
    expect(validateEvaluationForm({ ...valid, topK: 2.5 })).toBe('TopK 需为 1–20 的整数')
    expect(validateEvaluationForm({ ...valid, rrfK: 0 })).toBe('RRF k 需为 1–1000 的整数')
    expect(validateEvaluationForm({ ...valid, rrfK: 1001 })).toBe('RRF k 需为 1–1000 的整数')
    expect(validateEvaluationForm({ ...valid, datasetVersion: '   ' })).toBe('请填写评测数据集版本')
    expect(validateEvaluationForm({ ...valid, datasetVersion: 'x'.repeat(65) })).toBe(
      '评测数据集版本不能超过 64 个字符',
    )
  })
  it('recognizes terminal states and encodes export paths', () => {
    expect(evaluationTerminal('QUEUED')).toBe(false)
    expect(evaluationTerminal('RUNNING')).toBe(false)
    expect(evaluationTerminal('COMPLETED')).toBe(true)
    expect(evaluationTerminal('FAILED')).toBe(true)
    expect(evaluationExportPath('run/1 x', 'markdown')).toBe(
      '/knowledge/evaluations/run%2F1%20x?format=markdown',
    )
  })
  it('maps stable failure codes and formats metrics for display', () => {
    expect(evaluationFailureLabel('EXPECTED_DOC_BELOW_TOPK')).toBe('预期文档排在 TopK 之外')
    expect(evaluationFailureLabel(null)).toBe('无')
    expect(evaluationFailureLabel('SOMETHING_NEW')).toBe('SOMETHING_NEW')
    expect(evaluationRunErrorLabel('VECTOR_NOT_CONFIGURED')).toContain('向量检索未启用')
    expect(evaluationRunErrorLabel('OTHER')).toBe('评测失败（OTHER）')
    expect(evaluationRunErrorLabel(null)).toBe('')
    expect(formatMetric(0.8)).toBe('0.800')
    expect(formatMetric(null)).toBe('—')
    expect(formatMetric(Number.NaN)).toBe('—')
    expect(formatRate(0.05)).toBe('5.0%')
    expect(formatRate(0)).toBe('0.0%')
    expect(formatRate(undefined)).toBe('—')
  })
})
