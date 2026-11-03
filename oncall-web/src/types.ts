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
export interface IncidentFilters {
  page: number
  size: number
  status: string
  environment: string
  service: string
}
