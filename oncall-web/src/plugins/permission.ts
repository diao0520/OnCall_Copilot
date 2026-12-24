import type { App, Directive, DirectiveBinding } from 'vue'
import { usePermissionStore } from '@/stores/permission'

type PermissionValue = string | readonly string[] | undefined | null

function required(value: PermissionValue): string[] {
  if (!value) return []
  return Array.isArray(value) ? value.filter((item): item is string => !!item) : [value as string]
}

/**
 * 按钮级权限指令。
 *
 * `v-permission="'system:carbon:add'"`：缺少该权限标识时移除元素。
 * `v-permission="['a','b']"`：命中任意一个即可见。
 * `v-permission.any="[...]"`：同上，显式表达"任意命中"语义。
 *
 * 用移除而不是 `display:none`，保证键盘、读屏与端到端断言都看不到无权入口；
 * 真正的拦截仍在服务端，前端只负责不展示。
 */
function apply(element: HTMLElement, binding: DirectiveBinding<PermissionValue>): void {
  const store = usePermissionStore()
  const needed = required(binding.value)
  if (!needed.length) return
  const granted = binding.modifiers.all
    ? needed.every((permission) => store.can(permission))
    : store.canAny(...needed)
  if (granted) return
  element.parentNode?.removeChild(element)
}

export const permissionDirective: Directive<HTMLElement, PermissionValue> = {
  mounted: apply,
}

export function installPermission(app: App): void {
  app.directive('permission', permissionDirective)
}
