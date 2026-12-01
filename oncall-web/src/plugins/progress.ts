import NProgress from 'nprogress'
import 'nprogress/nprogress.css'

/**
 * 路由切换进度条（若依同样在 `permission.js` 里用它做导航反馈）。
 *
 * 关掉右上角的旋转图标：本项目的内容区本来就有加载骨架，
 * 再叠一个转圈只会显得界面在抖。
 */
NProgress.configure({ showSpinner: false, minimum: 0.15, speed: 320 })

export default NProgress
