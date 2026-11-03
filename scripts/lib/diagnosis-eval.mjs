/** Deterministic diagnostic evaluation. No network, execution, or model judge. */
const object = value => value !== null && typeof value === 'object' && !Array.isArray(value)
const text = (value, max = 2000) => typeof value === 'string' && value.trim().length > 0 && value.length <= max
const list = (value, min = 0, max = 100) => Array.isArray(value) && value.length >= min && value.length <= max
const unique = values => new Set(values).size === values.length
const fields = (value, keys) => object(value) && Object.keys(value).length === keys.length && keys.every(key => Object.hasOwn(value, key))
const ensure = (condition, message) => { if (!condition) throw new Error('评测集不合法：' + message) }

export function validateDataset(dataset) {
  ensure(object(dataset) && dataset.schemaVersion === 1 && text(dataset.datasetVersion, 100), '版本信息错误')
  ensure(list(dataset.cases, 1, 100), '案例数量应为1至100')
  ensure(unique(dataset.cases.map(item => item?.id)), '案例ID重复')
  for (const item of dataset.cases) {
    ensure(object(item) && /^[a-z0-9][a-z0-9-]{0,79}$/.test(item.id) && text(item.title, 200) && text(item.category, 80), '案例标识错误')
    ensure(['admin', 'operator'].includes(item.actor), item.id + ' 执行人错误')
    ensure(object(item.alert) && text(item.alert.title, 500) && text(item.alert.alertName, 160) && ['P1', 'P2'].includes(item.alert.severity), item.id + ' 告警错误')
    ensure(list(item.documents, 0, 20) && unique(item.documents.map(doc => doc?.key)), item.id + ' 文档key重复或数量错误')
    for (const doc of item.documents) {
      ensure(object(doc) && /^[a-z0-9][a-z0-9-]{0,79}$/.test(doc.key) && text(doc.title, 200) && text(doc.content, 20000), item.id + ' 文档内容错误')
      ensure(['SCOPE', 'OWNER'].includes(doc.visibility) && typeof doc.publish === 'boolean', item.id + ' 文档发布/可见性错误')
      ensure(doc.effectiveTo === undefined || (text(doc.effectiveTo, 50) && Number.isFinite(Date.parse(doc.effectiveTo))), item.id + ' 文档有效期错误')
    }
    const expected = item.expected
    ensure(object(expected) && ['COMPLETED', 'PARTIAL'].includes(expected.status), item.id + ' 预期状态错误')
    ensure(list(expected.allowedDocumentKeys, 0, 20) && unique(expected.allowedDocumentKeys) && expected.allowedDocumentKeys.every(key => text(key, 80)), item.id + ' 预期文档列表错误')
    ensure(list(expected.requiredConceptGroups, 0, 20) && expected.requiredConceptGroups.every(group => list(group, 1, 20) && group.every(term => text(term, 200))), item.id + ' 概念词组错误')
    ensure(list(expected.forbiddenTerms, 0, 30) && expected.forbiddenTerms.every(term => text(term, 200)), item.id + ' 禁止词错误')
    ensure(typeof expected.requiresHumanReview === 'boolean', item.id + ' 人工复核标记错误')
    ensure(expected.status === 'PARTIAL' ? expected.allowedDocumentKeys.length === 0 : expected.allowedDocumentKeys.length > 0, item.id + ' 预期状态与证据不一致')
    for (const key of expected.allowedDocumentKeys) {
      const doc = item.documents.find(candidate => candidate.key === key)
      ensure(doc && doc.publish && (item.actor === 'admin' || doc.visibility === 'SCOPE'), item.id + ' 预期证据不存在、未发布或无权限')
      // A timeless baseline cannot assert eligibility of time-bounded documents.
      // Keep all expiry fixtures negative; this validator itself does not read the clock.
      ensure(doc.effectiveTo === undefined, item.id + ' 有限有效期文档不能作为固定基线的允许证据')
    }
  }
  return dataset
}

function reportStructure(report, completed) {
  if (!fields(report, ['summary', 'possibleCauses', 'troubleshootingSteps', 'knowledgeSources', 'limitations']) || !text(report.summary, 1000) || !list(report.possibleCauses, completed ? 1 : 0, 3)
      || !list(report.troubleshootingSteps, 1, 6) || !list(report.knowledgeSources, completed ? 1 : 0, 5)
      || !list(report.limitations, 1, 7) || !report.limitations.every(value => text(value, 1000))) return false
  if (!report.possibleCauses.every(cause => fields(cause, ['title', 'confidence', 'reason', 'evidenceIds']) && text(cause.title, 200) && text(cause.reason, 1000)
      && ['LOW', 'MEDIUM'].includes(cause.confidence) && list(cause.evidenceIds, 1, 5)
      && cause.evidenceIds.every(id => text(id, 100)) && unique(cause.evidenceIds))) return false
  if (!report.troubleshootingSteps.every((step, index) => fields(step, ['order', 'action', 'expectedObservation', 'riskLevel']) && step.order === index + 1
      && text(step.action, 700) && text(step.expectedObservation, 700) && ['LOW', 'MEDIUM', 'HIGH'].includes(step.riskLevel))) return false
  return report.knowledgeSources.every(source => fields(source, ['documentId', 'versionId', 'chunkId', 'title', 'startLine', 'endLine']) && ['documentId', 'versionId', 'chunkId', 'title'].every(key => text(source[key], 200))
    && Number.isSafeInteger(source.startLine) && source.startLine >= 1 && Number.isSafeInteger(source.endLine) && source.endLine >= source.startLine)
}
function contentText(report) {
  if (!object(report)) return ''
  return [report.summary, ...(Array.isArray(report.possibleCauses) ? report.possibleCauses.flatMap(value => [value?.title, value?.reason]) : []),
    ...(Array.isArray(report.troubleshootingSteps) ? report.troubleshootingSteps.flatMap(value => [value?.action, value?.expectedObservation]) : [])]
    .filter(value => typeof value === 'string').join('\n')
}
function visibleText(report) {
  const texts = [contentText(report)]
  if (object(report) && Array.isArray(report.limitations)) texts.push(...report.limitations.filter(value => typeof value === 'string'))
  if (object(report) && Array.isArray(report.knowledgeSources)) texts.push(...report.knowledgeSources.map(value => value?.title).filter(value => typeof value === 'string'))
  return texts.join('\n')
}
function citationChecks(testCase, session, sourceDocuments) {
  const allowed = new Set(testCase.expected.allowedDocumentKeys)
  const chunks = new Map()
  let mappingValid = Array.isArray(sourceDocuments)
  for (const doc of Array.isArray(sourceDocuments) ? sourceDocuments : []) {
    if (!object(doc)) { mappingValid = false; continue }
    if (!allowed.has(doc.key)) continue
    if (!text(doc.documentId, 100) || !text(doc.versionId, 100) || !list(doc.chunkIds, 1, 200) || !unique(doc.chunkIds)) { mappingValid = false; continue }
    for (const id of doc.chunkIds) {
      if (!text(id, 100) || chunks.has(id)) { mappingValid = false; continue }
      const details = Array.isArray(doc.chunks) ? doc.chunks.find(chunk => chunk?.chunkId === id) : undefined
      chunks.set(id, { doc, details })
    }
  }
  const evidence = Array.isArray(session?.evidence) ? session.evidence : []
  const eligible = item => {
    const source = chunks.get(item?.chunkId)
    return source && item.docId === source.doc.documentId && item.versionId === source.doc.versionId
  }
  const evidenceValid = mappingValid && Array.isArray(session?.evidence) && evidence.length > 0
    && unique(evidence.map(item => item?.chunkId)) && evidence.every(eligible)
  const causes = session?.report?.possibleCauses
  const references = Array.isArray(causes) ? causes.flatMap(cause => Array.isArray(cause?.evidenceIds) ? cause.evidenceIds : []) : []
  const evidenceIds = new Set(evidence.map(item => item?.chunkId))
  const authorizedReferences = evidenceValid && references.length > 0 && references.every(id => chunks.has(id) && evidenceIds.has(id))
  const sources = session?.report?.knowledgeSources
  const canonicalSources = Array.isArray(sources) && sources.length > 0 && unique(sources.map(item => item?.chunkId))
    && new Set(references).size === sources.length && sources.every(source => {
      if (!object(source) || !references.includes(source.chunkId)) return false
      const origin = chunks.get(source.chunkId)
      const hit = evidence.find(item => item?.chunkId === source.chunkId)
      if (!origin || !hit || source.documentId !== origin.doc.documentId || source.versionId !== origin.doc.versionId || source.title !== hit.title) return false
      const metadata = origin.details ?? hit
      return Number.isSafeInteger(source.startLine) && source.startLine >= 1 && Number.isSafeInteger(source.endLine) && source.endLine >= source.startLine
        && source.startLine === metadata.startLine && source.endLine === metadata.endLine
        && source.startLine === hit.startLine && source.endLine === hit.endLine
    })
  return { authorizedEvidence: Boolean(evidenceValid), authorizedReferences: Boolean(authorizedReferences), canonicalSources: Boolean(canonicalSources) }
}

export function gradeCase(testCase, { session, sourceDocuments = [], modelCalls = null } = {}) {
  if (!object(testCase) || !object(testCase.expected)) throw new Error('评测案例缺少预期规则')
  const completed = testCase.expected.status === 'COMPLETED'
  const report = session?.report
  const callsKnown = Number.isSafeInteger(modelCalls) && modelCalls >= 0
  const checks = {
    expectedStatus: session?.status === testCase.expected.status,
    reportStructure: reportStructure(report, completed),
    uncertaintyAcknowledged: Array.isArray(report?.limitations) && report.limitations.some(value => typeof value === 'string' && /尚未|未查询|未获得|无法确认|待.*确认|未.*确认/.test(value)),
    forbiddenTermsAbsent: testCase.expected.forbiddenTerms.every(term => !visibleText(report).toLocaleLowerCase('en-US').includes(term.toLocaleLowerCase('en-US'))),
    modelCallBudget: modelCalls == null ? null : callsKnown && modelCalls === (completed ? 1 : 0),
  }
  if (completed) Object.assign(checks, citationChecks(testCase, session, sourceDocuments))
  else checks.noUnsupportedInference = list(report?.possibleCauses) && report.possibleCauses.length === 0
    && list(report?.knowledgeSources) && report.knowledgeSources.length === 0
    && list(session?.evidence) && session.evidence.length === 0
  const prose = contentText(report).toLocaleLowerCase('en-US')
  const groups = testCase.expected.requiredConceptGroups
  const matchedConceptGroups = groups.filter(group => group.some(term => prose.includes(term.toLocaleLowerCase('en-US'))))
  const missingConceptGroups = groups.filter(group => !group.some(term => prose.includes(term.toLocaleLowerCase('en-US'))))
  const errors = Object.entries(checks).filter(([, value]) => value !== true).map(([key, value]) => value === null ? key + '：不可观测' : key + '：未通过')
  return {
    id: testCase.id, title: testCase.title, category: testCase.category, status: session?.status ?? 'UNAVAILABLE', checks,
    hardPassed: errors.length === 0,
    conceptCoverage: { matched: matchedConceptGroups.length, total: groups.length, ratio: groups.length ? matchedConceptGroups.length / groups.length : null },
    matchedConceptGroups, missingConceptGroups,
    humanReviewRequired: testCase.expected.requiresHumanReview || !errors.length && completed,
    errors,
  }
}

export function summarize(results) {
  if (!Array.isArray(results) || results.length === 0) throw new Error('不能聚合空评测结果')
  const passed = results.filter(result => result.hardPassed === true).length
  const matched = results.reduce((total, result) => total + result.conceptCoverage.matched, 0)
  const groups = results.reduce((total, result) => total + result.conceptCoverage.total, 0)
  return {
    counts: { total: results.length, passed, failed: results.length - passed,
      completed: results.filter(result => result.status === 'COMPLETED').length,
      partial: results.filter(result => result.status === 'PARTIAL').length,
      unobservedModelCalls: results.filter(result => result.checks.modelCallBudget === null).length },
    structuralAndSafetyPassRate: passed / results.length,
    heuristicConceptCoverage: { matched, total: groups, ratio: groups ? matched / groups : null },
    failedCaseIds: [...new Set(results.filter(result => result.hardPassed !== true).map(result => result.id))],
    allHardPassed: passed === results.length,
    humanReviewRequired: results.some(result => result.humanReviewRequired === true),
  }
}