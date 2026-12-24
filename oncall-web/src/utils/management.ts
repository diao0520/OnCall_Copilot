export interface Identity {
  username: string
  roles: string[]
  permissions?: string[]
  services?: string[]
  environments?: string[]
}
export interface PermissionOption {
  id: string
  label: string
}
export type ManagementKind = 'users' | 'sources' | 'rules' | 'routes'
export interface RuleCondition {
  field: string
  operator: string
  value: string
}
export interface ManagedRecord {
  username?: string
  code?: string
  id?: string
  version: number
  displayName?: string
  name?: string
  enabled: boolean
  role?: string
  roleIds?: string[]
  roleCodes?: string[]
  permissions?: string[]
  permissionOverrides?: string[] | null
  lockedUntil?: string | null
  failedLoginCount?: number
  services?: string[]
  environments?: string[]
  sourceType?: string
  environment?: string
  cluster?: string
  namespace?: string
  priority?: number
  stopOnMatch?: boolean
  conditions?: RuleCondition[]
  severity?: string
  service?: string
  ownerId?: string
  ownerTeam?: string
}
export function recordKey(kind: ManagementKind, row: ManagedRecord): string {
  return (kind === 'users' ? row.username : kind === 'sources' ? row.code : row.id) ?? ''
}
export function commaValues(value: string): string[] {
  return [
    ...new Set(
      value
        .split(',')
        .map((item) => item.trim())
        .filter(Boolean),
    ),
  ]
}
export function strongerSeverities(current: string): string[] {
  const values = ['SEV1', 'SEV2', 'SEV3', 'SEV4']
  const index = values.indexOf(current)
  return index < 0 ? values : values.slice(0, index)
}

export function permissionOverride(
  role: string,
  custom: boolean,
  permissions: readonly string[],
): string[] | null {
  return role === 'ADMIN' || !custom ? null : [...new Set(permissions)]
}
