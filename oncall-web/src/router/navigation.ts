import type { WorkspaceRoute } from './paths'

export interface NavigationEntry {
  kind: WorkspaceRoute['kind']
  label: string
  icon: string
}

/** 侧边栏与移动端导航的唯一数据源。 */
export const navigation: readonly NavigationEntry[] = [
  { kind: 'incidents', label: '事件管理', icon: '事' },
  { kind: 'dashboard', label: '总览', icon: '总' },
  { kind: 'knowledge', label: '知识库', icon: '知' },
  { kind: 'management', label: '业务管理', icon: '管' },
  { kind: 'operations', label: '运营看板', icon: '营' },
  { kind: 'work-orders', label: '工单列表', icon: '单' },
  { kind: 'reliability', label: '消息可靠性', icon: '信' },
]

export function navigationLabel(kind: WorkspaceRoute['kind']): string {
  return navigation.find((entry) => entry.kind === kind)?.label ?? ''
}
