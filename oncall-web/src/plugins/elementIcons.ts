import type { App } from 'vue'
import * as ElementPlusIcons from '@element-plus/icons-vue'

/**
 * 图标全局注册前缀。
 *
 * 保留 `ElIcon` 前缀而不是像若依那样裸注册，是为了避开图标名与业务组件撞车：
 * 图标里有一批 `Document`、`Filter`、`Setting`、`Search`、`User`、`Menu`、`Message`、
 * `Ticket` 这类通用名，裸注册后一旦业务侧出现同名组件，Vue 只会静默用错，不会报错。
 *
 * 改成裸注册只需把这里置空字符串，并同步重新生成 `src/types/icons.d.ts`。
 */
const prefix = 'ElIcon'

/**
 * 全局注册全部 Element Plus 图标（当前 293 个），模板中直接写 `<ElIconArrowRight />`。
 *
 * 类型声明在 `src/types/icons.d.ts`，由本文件的前缀决定，改前缀必须同步重新生成。
 */
export default {
  install(app: App): void {
    for (const [name, component] of Object.entries(ElementPlusIcons)) {
      app.component(prefix + name, component)
    }
  },
}

export { prefix as iconPrefix }
