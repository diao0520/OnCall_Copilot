import type { IncidentStatus } from '@/types'

/** 剩余时间进入最后 5 分钟时高亮为 warning；仅前端展示提示，不改变后端升级时限。 */
export const ACK_SLA_WARNING_MS = 5 * 60 * 1000

export type AckSlaTone = 'normal' | 'warning' | 'danger'
export type AckSlaPhase = 'none' | 'countdown' | 'overdue'
export type AckSlaTagType = 'primary' | 'warning' | 'danger' | 'info'

export interface AckSlaView {
  phase: AckSlaPhase
  tone: AckSlaTone | null
  remainingMs: number
  label: string
}

/** 不在 ACK 计时窗口内的中性结果（未确认前且仍有截止时间才计时）。 */
export const NO_ACK_SLA: AckSlaView = Object.freeze({
  phase: 'none',
  tone: null,
  remainingMs: 0,
  label: '',
})

/** 将秒数格式化为 HH:MM:SS；小时不按 24 回绕，便于显示超过一天的剩余/超时时间。 */
export function formatSlaDuration(totalSeconds: number): string {
  const seconds = Math.max(0, Math.trunc(totalSeconds))
  const hours = Math.floor(seconds / 3600)
  const minutes = Math.floor((seconds % 3600) / 60)
  const rest = seconds % 60
  return [hours, minutes, rest].map((value) => String(value).padStart(2, '0')).join(':')
}

/**
 * 计算事件的 ACK SLA 展示状态。
 * 后端在 OPEN 且尚未确认、未达到最高升级层级时给出 ackDeadline；
 * 到达截止时间后返回 overdue，由后端升级任务按级别重置或清空截止时间。
 */
export function ackSlaState(
  incident: {
    status: IncidentStatus
    acknowledgedAt: string | null
    ackDeadline?: string | null
  },
  nowMs: number,
): AckSlaView {
  if (incident.status !== 'OPEN' || incident.acknowledgedAt || !incident.ackDeadline) {
    return NO_ACK_SLA
  }
  const deadlineMs = Date.parse(incident.ackDeadline)
  if (!Number.isFinite(deadlineMs)) return NO_ACK_SLA
  const remainingMs = deadlineMs - nowMs
  if (remainingMs <= 0) {
    return {
      phase: 'overdue',
      tone: 'danger',
      remainingMs,
      label: 'ACK 已超时 ' + formatSlaDuration(Math.floor(-remainingMs / 1000)),
    }
  }
  return {
    phase: 'countdown',
    tone: remainingMs <= ACK_SLA_WARNING_MS ? 'warning' : 'normal',
    remainingMs,
    label:
      'ACK 剩余 ' + formatSlaDuration(Math.ceil(remainingMs / 1000)),
  }
}

export function ackSlaTagType(tone: AckSlaTone | null): AckSlaTagType {
  switch (tone) {
    case 'normal':
      return 'primary'
    case 'warning':
      return 'warning'
    case 'danger':
      return 'danger'
    default:
      return 'info'
  }
}
