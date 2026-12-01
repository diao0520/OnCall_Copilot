export interface DependencyRule {
  id: string
  version: number
  enabled: boolean
  primaryService: string
  primaryAlert: string
  dependentService: string
  dependentAlert: string
  environment: string
  cluster: string
  windowSeconds: number
  resourceLabel?: string | null
  notificationKinds: string[]
}

export interface ActiveMaintenanceSilence {
  id: string
  reason: string
  endsAt: string
}

export interface MaintenanceSilence extends ActiveMaintenanceSilence {
  version: number
  service: string
  environment: string
  cluster: string
  alertName?: string | null
  startsAt: string
  cancelledAt?: string | null
  cancelReason?: string | null
}

export function silenceStatus(silence: MaintenanceSilence, now = Date.now()): string {
  if (silence.cancelledAt) return '已取消'
  if (now >= Date.parse(silence.endsAt)) return '已结束'
  if (now < Date.parse(silence.startsAt)) return '待生效'
  return '静默生效'
}
