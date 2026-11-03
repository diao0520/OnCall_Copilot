import { describe, expect, it } from 'vitest'
import { documentQuery, validateMarkdown } from './knowledge'
describe('Markdown intake validation', () => {
  it('accepts plain Markdown without interpreting markup', () => {
    expect(validateMarkdown('runbook.md', '# Runbook\n<script>alert(1)</script>')).toBe('')
  })
  it('rejects paths, traversal, unsupported files and empty documents', () => {
    for (const filename of [
      '../runbook.md',
      'dir/runbook.md',
      'dir\\runbook.md',
      'a..md',
      'runbook.pdf',
    ])
      expect(validateMarkdown(filename, 'text')).not.toBe('')
    expect(validateMarkdown('empty.md', '  \n')).not.toBe('')
  })
  it('enforces character and UTF-8 byte ceilings', () => {
    expect(validateMarkdown('large.md', 'a'.repeat(200001))).not.toBe('')
    expect(validateMarkdown('unicode.md', '中'.repeat(180000))).not.toBe('')
    expect(validateMarkdown('boundary.md', 'a'.repeat(200000))).toBe('')
  })
})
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
