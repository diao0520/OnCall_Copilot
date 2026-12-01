import { describe, expect, it } from 'vitest'
import {
  documentQuery,
  validateKnowledgeFile,
  knowledgeUploadForm,
} from '@/api/knowledge'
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
