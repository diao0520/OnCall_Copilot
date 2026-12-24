// 由 `src/plugins/elementIcons.ts` 的全局注册产生：前缀固定 `ElIcon`，
// 模板中可直接写 <ElIconUser />。只声明实际注册的图标，新增图标需同步两处：
// 1. `src/plugins/elementIcons.ts` 的 `icons` 对象；
// 2. 本文件的 `GlobalComponents` 声明。
import type * as Icons from '@element-plus/icons-vue'

declare module 'vue' {
  export interface GlobalComponents {
    ElIconLock: typeof Icons.Lock
    ElIconUser: typeof Icons.User
  }
}
