import { describe, expect, it } from 'vitest'
import { normalizeCapabilities, vectorTaskTerminal } from '@/api/knowledge'
describe('retrieval capability boundaries', () => {
  it('defaults to keyword when unavailable or malformed', () => {
    for (const value of [
      null,
      undefined,
      {},
      { items: [] },
      { vectorEnabled: false, availableStrategies: ['DENSE'] },
    ])
      expect(normalizeCapabilities(value)).toMatchObject({
        vectorEnabled: false,
        availableStrategies: ['KEYWORD'],
      })
  })
  it('only accepts declared strategies and bounded metadata', () => {
    expect(
      normalizeCapabilities({
        vectorEnabled: true,
        availableStrategies: ['DENSE', 'shell', 'HYBRID'],
        dimension: -1,
        embeddingModel: 123,
        defaultStrategy: 'unknown',
      }),
    ).toEqual({
      vectorEnabled: true,
      availableStrategies: ['KEYWORD', 'DENSE', 'HYBRID'],
      dimension: null,
      embeddingModel: null,
      defaultStrategy: 'KEYWORD',
      modelRevision: null,
      collection: null,
    })
  })
  it('preserves declared provider revision without exposing secret configuration', () => {
    expect(
      normalizeCapabilities({
        vectorEnabled: true,
        availableStrategies: ['KEYWORD', 'HYBRID'],
        dimension: 768,
        embeddingModel: 'model',
        modelRevision: 'v1',
        collection: 'docs',
        apiKey: 'secret',
      }),
    ).toEqual({
      vectorEnabled: true,
      availableStrategies: ['KEYWORD', 'HYBRID'],
      dimension: 768,
      embeddingModel: 'model',
      modelRevision: 'v1',
      collection: 'docs',
      defaultStrategy: 'KEYWORD',
    })
  })
  it('only terminal task states stop polling', () => {
    for (const state of ['READY', 'FAILED', 'DELETED']) expect(vectorTaskTerminal(state)).toBe(true)
    for (const state of ['PENDING', 'EMBEDDING', 'INDEXING', 'UNKNOWN'])
      expect(vectorTaskTerminal(state)).toBe(false)
  })
})

it('preserves sparse retrieval without an embedding provider', () => {
  expect(
    normalizeCapabilities({
      vectorEnabled: false,
      availableStrategies: ['KEYWORD', 'BM25', 'SPARSE', 'DENSE'],
      defaultStrategy: 'BM25',
      embeddingModel: 'unavailable',
    }),
  ).toMatchObject({
    vectorEnabled: false,
    availableStrategies: ['KEYWORD', 'BM25', 'SPARSE'],
    defaultStrategy: 'BM25',
    embeddingModel: null,
  })
})
