import type { IncidentStatus, TransitionAction } from './types'
export const statusLabels: Record<IncidentStatus, string> = {
  OPEN: '待认领',
  ACKNOWLEDGED: '已确认',
  INVESTIGATING: '调查中',
  MITIGATED: '已缓解',
  RESOLVED: '已恢复',
  CLOSED: '已关闭',
}
export const actionLabels: Record<TransitionAction, string> = {
  ACKNOWLEDGE: '确认并认领',
  START_INVESTIGATION: '开始调查',
  MARK_MITIGATED: '标记已缓解',
}
export const nextActions: Partial<Record<IncidentStatus, TransitionAction>> = {
  OPEN: 'ACKNOWLEDGE',
  ACKNOWLEDGED: 'START_INVESTIGATION',
  INVESTIGATING: 'MARK_MITIGATED',
}
export function formatTime(value: string | null | undefined): string {
  if (!value) return '—'
  const date = new Date(value)
  return Number.isNaN(date.getTime())
    ? '时间不可用'
    : new Intl.DateTimeFormat('zh-CN', {
        month: '2-digit',
        day: '2-digit',
        hour: '2-digit',
        minute: '2-digit',
        second: '2-digit',
        hour12: false,
      }).format(date)
}
