import { expect, it } from 'vitest'
import { commaValues, recordKey, strongerSeverities, permissionOverride } from '@/utils/management'
it('服务范围去重并去除空值，不产生隐含通配权限', () => {
  expect(commaValues('orders, billing, orders, ,')).toEqual(['orders', 'billing'])
  expect(commaValues(' , ')).toEqual([])
})
it('升级选项只允许更高严重程度', () => {
  expect(strongerSeverities('SEV1')).toEqual([])
  expect(strongerSeverities('SEV3')).toEqual(['SEV1', 'SEV2'])
  expect(strongerSeverities('UNKNOWN')).toEqual(['SEV1', 'SEV2', 'SEV3', 'SEV4'])
})
it('管理记录采用各资源稳定业务标识', () => {
  expect(recordKey('users', { username: 'operator', version: 2, enabled: true })).toBe('operator')
  expect(recordKey('sources', { code: 'sky', version: 1, enabled: true })).toBe('sky')
  expect(recordKey('routes', { id: 'route-1', version: 0, enabled: true })).toBe('route-1')
})

it('角色默认与管理员权限由后端决定，自定义空列表保持只读', () => {
  expect(permissionOverride('ADMIN', true, ['note:write'])).toBeNull()
  expect(permissionOverride('ONCALL', false, ['note:write'])).toBeNull()
  expect(permissionOverride('VIEWER', true, [])).toEqual([])
  expect(permissionOverride('ONCALL', true, ['note:write', 'note:write'])).toEqual(['note:write'])
})
