import { describe, expect, it } from 'vitest'
import {
  ACK_SLA_WARNING_MS,
  NO_ACK_SLA,
  ackSlaState,
  ackSlaTagType,
  formatSlaDuration,
} from '@/utils/incident-sla'

const now = Date.parse('2026-12-22T12:00:00.000Z')
const open = (ackDeadline: string | null | undefined) => ({
  status: 'OPEN' as const,
  acknowledgedAt: null,
  ackDeadline,
})

describe('ACK SLA 倒计时', () => {
  it('未到期的 OPEN 事件显示剩余时间，超过 5 分钟为普通样式', () => {
    const state = ackSlaState(open('2026-12-22T14:00:00.000Z'), now)
    expect(state).toMatchObject({
      phase: 'countdown',
      tone: 'normal',
      remainingMs: 2 * 60 * 60 * 1000,
      label: 'ACK 剩余 02:00:00',
    })
  })

  it('剩余不足 1 秒按 1 秒向上取整，进入最后 5 分钟转为 warning', () => {
    expect(ackSlaState(open(new Date(now + 500).toISOString()), now)).toMatchObject({
      phase: 'countdown',
      tone: 'warning',
      label: 'ACK 剩余 00:00:01',
    })
    expect(
      ackSlaState(open(new Date(now + ACK_SLA_WARNING_MS).toISOString()), now),
    ).toMatchObject({ phase: 'countdown', tone: 'warning', label: 'ACK 剩余 00:05:00' })
    expect(
      ackSlaState(open(new Date(now + ACK_SLA_WARNING_MS + 1000).toISOString()), now),
    ).toMatchObject({ phase: 'countdown', tone: 'normal', label: 'ACK 剩余 00:05:01' })
  })

  it('到达或超过截止时间显示超时累计，小时不按 24 回绕', () => {
    expect(ackSlaState(open(new Date(now).toISOString()), now)).toMatchObject({
      phase: 'overdue',
      tone: 'danger',
      remainingMs: 0,
      label: 'ACK 已超时 00:00:00',
    })
    expect(
      ackSlaState(open(new Date(now - (25 * 3600 + 61) * 1000).toISOString()), now),
    ).toMatchObject({ phase: 'overdue', tone: 'danger', label: 'ACK 已超时 25:01:01' })
    expect(ackSlaState(open(new Date(now - 900).toISOString()), now)).toMatchObject({
      phase: 'overdue',
      label: 'ACK 已超时 00:00:00',
    })
  })

  it('已确认、非 OPEN 或缺少/非法截止时间时不计时', () => {
    expect(ackSlaState({ ...open('2026-12-22T14:00:00.000Z'), acknowledgedAt: '2026-12-22T12:01:00Z' }, now)).toBe(NO_ACK_SLA)
    for (const status of ['ACKNOWLEDGED', 'INVESTIGATING', 'MITIGATED', 'RESOLVED', 'CLOSED'] as const) {
      expect(ackSlaState({ status, acknowledgedAt: null, ackDeadline: '2026-12-22T14:00:00.000Z' }, now)).toBe(NO_ACK_SLA)
    }
    expect(ackSlaState(open(null), now)).toBe(NO_ACK_SLA)
    expect(ackSlaState(open(undefined), now)).toBe(NO_ACK_SLA)
    expect(ackSlaState(open('not-a-time'), now)).toBe(NO_ACK_SLA)
  })

  it('持续时间格式与 Element Plus 标签色映射稳定', () => {
    expect(formatSlaDuration(0)).toBe('00:00:00')
    expect(formatSlaDuration(3661)).toBe('01:01:01')
    expect(formatSlaDuration(-5)).toBe('00:00:00')
    expect(ackSlaTagType('normal')).toBe('primary')
    expect(ackSlaTagType('warning')).toBe('warning')
    expect(ackSlaTagType('danger')).toBe('danger')
    expect(ackSlaTagType(null)).toBe('info')
  })
})
