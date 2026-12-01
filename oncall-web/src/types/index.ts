export type IncidentStatus =
  | 'OPEN'
  | 'ACKNOWLEDGED'
  | 'INVESTIGATING'
  | 'MITIGATED'
  | 'RESOLVED'
  | 'CLOSED'
export type TransitionAction = 'ACKNOWLEDGE' | 'START_INVESTIGATION' | 'MARK_MITIGATED'
export interface Incident {
  incidentId: string
  title: string
  severity: string
  status: IncidentStatus
  service: string
  environment: string
  cluster: string
  namespace: string | null
  alertCount: number
  version: number
  assigneeId: string | null
  firstOccurredAt: string
  lastObservedAt: string
}
export interface TimelineEntry {
  id: string
  eventType: string
  summary: string
  actorId: string | null
  occurredAt: string
}
export interface Alert {
  eventId: string
  sourceEventId: string
  status: string
  severity: string
  instance: string | null
  occurredAt: string
}
export interface IncidentPage {
  items: Incident[]
  total: number
  page: number
  size: number
}
export interface IncidentRelation {
  relationId: string
  type: 'RELATED'
  automatic?: {
    primaryIncidentId: string
    ruleId: string
    ruleVersion: number
    deltaMillis: number
    suppressionActive: boolean
    notificationKinds: string[]
  } | null
  otherIncident: Incident
  reason: string
  createdBy: string
  createdAt: string
  unlinkReason: string | null
  unlinkedBy: string | null
  unlinkedAt: string | null
}
export interface IncidentRelationPage extends Omit<IncidentPage, 'items'> {
  items: IncidentRelation[]
}
export interface IncidentFilters {
  page: number
  size: number
  status: string
  environment: string
  service: string
}
