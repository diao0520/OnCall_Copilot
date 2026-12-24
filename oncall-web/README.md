# OnCall Copilot 前端

面向值班人员的中文工作台，覆盖事件处置、AI 诊断、工单与恢复验证、知识库、业务管理、运营看板和消息可靠性。采用 Vue 3.5、TypeScript 5.9、Vite 8、Element Plus 2.14、Pinia 4 和 Vue Router 5.4。界面截图见[项目 README](../README.md#界面预览)。

## 目录结构

源码按 Vue 社区通行方式分层，跨层引用统一使用 `@/` 别名（指向 `src/`）：

```
src/
├── main.ts                     初始化主题、路由、状态、权限与 UI 组件
├── App.vue                     根组件，只渲染 <router-view />
├── router/                     路由定义与地址解析
│   ├── index.ts                路由表、守卫、parseRoute；引用方式：`@/router`
│   ├── paths.ts                WorkspaceRoute 类型、routePath、routeLocation
│   └── navigation.ts           侧边栏导航项与标题
├── stores/                     跨组件共享状态（Pinia setup store）
│   ├── session.ts              会话令牌与登录错误（仅内存）
│   ├── auth.ts                 登录、登出、会话失效
│   ├── incidents.ts            事件列表、筛选条件、分页与统计
│   └── permission.ts           服务端菜单和按钮权限
├── layouts/
│   └── DefaultLayout.vue       应用外壳：侧边栏、顶栏、多标签页、router-view
├── plugins/                    应用级插件
│   ├── element.ts              首次进入工作区时注册的 Element Plus 组件
│   ├── elementIcons.ts         少数共享图标的全局注册
│   └── permission.ts           v-permission 按钮可见性指令
├── composables/useTheme.ts      系统主题与手动偏好
├── api/                        后端接口封装，一个领域一个模块
│   ├── client.ts               fetch 封装、ApiError、createApi、errorMessage
│   ├── auth.ts                 登录与登出
│   ├── diagnosis.ts            诊断
│   ├── diagnosis-graph.ts      诊断关系图
│   ├── knowledge.ts            知识库
│   ├── rbac.ts                 用户、角色、菜单和当前权限
│   ├── analytics.ts            运营统计与模型成本
│   ├── postmortem.ts           复盘
│   ├── recovery.ts             恢复验证
│   ├── tickets.ts              工单
│   └── tools.ts                工具证据
├── types/                      共享领域类型（Incident、Alert、TimelineEntry 等）
│   ├── index.ts                引用方式：`@/types`
│   └── icons.d.ts              图标全局组件的类型声明（由图标包自动生成）
├── utils/                      无状态纯函数
│   ├── presentation.ts         状态/动作中文标签、时间格式化
│   ├── management.ts           管理页表单与权限辅助
│   └── alert-policy.ts         依赖规则与静默
├── views/                      路由级页面（<域>/index.vue）
│   ├── login/index.vue         登录页
│   ├── incidents/index.vue     事件工作台：列表、筛选、分页、详情抽屉
│   ├── operations/index.vue
│   ├── management/index.vue
│   ├── knowledge/index.vue
│   ├── work-orders/index.vue
│   └── reliability/index.vue
├── components/                 按业务域分组的子组件
│   ├── incident/               事件抽屉与各类面板
│   ├── diagnosis/              诊断、关系图、工具证据
│   ├── ticket/                 工单、恢复验证、处置历史
│   ├── postmortem/             复盘
│   ├── knowledge/              知识文档抽屉
│   └── management/             告警策略、通知渠道
└── assets/                     品牌标志与全局样式
```

测试文件与被测模块同目录，命名 `<module>.test.ts`。新增模块请沿用该分层，不要再把文件平铺到 `src/` 根下。

## 加载与界面

登录页只导入自己的 Element Plus 控件，工作区控件在首次进入工作区时注册；两者共用全局组件样式与中文配置。Vite 分包保留 Vue 运行时与图表依赖分组，Element Plus 控件和图标由构建器自动分包。事件详情的业务面板按标签加载，活动时间线和关联告警各自请求、重试，切换标签时复用本次打开抽屉期间已加载的数据。

登录页和工作台的右上角可以切换浅色和夜间模式。首次访问跟随系统配色；手动选择后，只将 `light` 或 `dark` 写入浏览器的 `oncall-theme`，不保存登录凭据。共享颜色、边框和焦点样式由 `src/assets/styles/base.css` 定义，Element Plus 的主题适配集中在 `src/assets/styles/element-ui.css`，按钮沿用组件的 32px 默认规格和 24px 紧凑规格。

品牌标志源文件为 [`oncall-copilot.svg`](src/assets/brand/oncall-copilot.svg)。登录页、工作台侧栏和浏览器标签页共用同一图形；产品名由页面文本呈现，无需为不同配色另备图片。

事件列表在 760px 及以下使用卡片，筛选默认收起，展开后仍使用同一组筛选字段、URL 和分页状态。事件详情面板入口自动换行，窄屏也可直接看到全部入口。

## 本地启动

在该目录执行：

```powershell
nvm use 22.23.2
npm ci
npm run dev
```

开发服务仅监听本机，默认地址为 <http://127.0.0.1:5173>。Vite 将 `/api` 与 `/actuator` 代理至 <http://127.0.0.1:8080>。如果后端监听其他端口，在启动前设置 `$env:ONCALL_BACKEND_URL`（例如 `http://127.0.0.1:18085`），或在 `oncall-web/.env.local` 中配置 `ONCALL_BACKEND_URL`。使用后端配置的账户登录，页面没有默认口令。

若当前会话无法更改 nvm 符号链接，可为该 PowerShell 会话指定已安装版本：

```powershell
$env:Path = "$env:LOCALAPPDATA\nvm\v22.23.2;" + $env:Path
npm run dev
```

## URL 入口与验收范围

前端使用 URL 片段路由，静态部署可直接打开深链接。刷新后需要重新认证，认证通过后回到原页面。页面切换支持浏览器后退和前进。事件列表将已应用的筛选条件和页码保存在 URL，凭据仅存内存。

| PRD | 已有入口 | 范围与缺口 |
| --- | --- | --- |
| UI-01 登录与工作空间 | / | 登录、退出及业务管理中的当前身份和权限范围。 |
| UI-02 概览 | /#/dashboard | 按服务、环境和时间显示已授权的 Incident 总数、处置中和已关闭，并可跳到对应事件。按相同范围显示 SEV1/2 活跃数、未认领及最久等待时间，并链接我的工单。依赖健康仍需汇总接口。运营看板 /#/operations 另含模型成本面板：按 `cost:read` 权限控制（V66 默认仅管理员角色拥有），按模型/会话分组、1/7/30 天，估算与实际成本分列并标注，不跨币种汇总。 |
| UI-03 事件列表 | /#/incidents?service=orders&environment=prod | 九项筛选和分页写入 URL；提供当前页摘要和 ACK SLA。列表导出未实现，总数权限过滤的验收证据待补。 |
| UI-04 事件详情 | /#/incidents/{incidentId} | 活动时间线、关联告警、AI 诊断、证据、工单、复盘、关联事件、维护静默、负责人/升级/备注、业务追踪；恢复验证在工单面板中。 |
| UI-05 AI 诊断 | /#/incidents/{incidentId}/diagnosis | 当前与历史诊断、进度、报告、人工根因修正和修订记录；受配额或成本预算限制时展示服务端返回的提示。 |
| UI-06 证据详情 | /#/incidents/{incidentId}/evidence | 复用现有诊断历史与工具证据读取路径，支持查看会话证据。 |
| UI-07 工单与审批 | /#/work-orders 或 /#/incidents/{incidentId}/tickets?workOrder={workOrderId} | 授权范围内分页、状态及仅我负责筛选。详情包含审批、工单历史和恢复操作。 |
| UI-08 知识库 | /#/knowledge 或 /#/knowledge/{documentId} | 知识上传、搜索、文档版本和索引详情；有 `knowledge:evaluate` 权限时可运行离线检索评测，查看指标和失败案例，并导出 JSON、Markdown 或 CSV。 |
| UI-09 告警管理 | /#/management/sources、/#/management/rules、/#/management/notification-channels | 已有告警源、规则和策略。通知通道可审计地暂停与恢复，查看服务端开关。机器人密钥和测试发送由部署流程管理。 |
| UI-10 可靠性 | /#/reliability | 具权人员查看最近告警/工单 Outbox、通知任务和应用隔离记录。处理死信前预览目标并填写原因；Broker 原生死信由运维工具读取。 |
| UI-11 复盘 | /#/incidents/{incidentId}/postmortems | 复盘编辑、审批、发布及索引状态。 |

有相应权限的管理员可访问 `/#/management/users`、`/#/management/roles` 和 `/#/management/menus`。真实联调需连接提供 `/api/v1/auth/profile`、诊断反馈、知识评测和模型成本等配套接口且已执行相应数据库迁移的后端。权限资料请求失败时，工作台使用静态导航兜底，依赖按钮权限的入口不会展示；服务端仍是鉴权依据。

## 验证

```powershell
npm run build
npm run lint
npm run test:coverage
npm run e2e
```

`npm run build` 包含 `vue-tsc` 类型检查，产物位于 `dist/`。单元测试覆盖 API、会话与权限状态、筛选和展示规则；覆盖率门禁针对 [`src/api/client.ts`](src/api/client.ts)，不代表整个 UI 的覆盖率。

Playwright 覆盖登录及深链接、事件处置、权限、双主题、移动布局、知识评测和模型成本。Windows 默认使用系统 Edge；Linux 和 macOS 默认使用 Playwright Chromium（需要时先运行 `npx playwright install chromium`），可用环境变量 `PLAYWRIGHT_CHANNEL=chrome` 选择已安装的 Chrome。测试通过拦截请求提供模拟 API，不代表真实后端联调；应用正常运行时不会注入模拟数据。

## 认证与行为边界

- Bearer 令牌仅保存在当前页面内存，不写 localStorage、Cookie 或 URL，刷新后重新登录。部署时通过 HTTPS 与后端同源提供页面；开发代理用于本机联调。
- 写请求携带 `X-OnCall-Client: web`，状态操作提交 `expectedVersion` 与处理理由。会话失效返回登录页；事件状态操作遇到 409 时更新详情并提示检查最新状态。
- 工单与恢复验证在事件详情中按权限提供；`MITIGATED` 不提供直接恢复或关闭按钮。
- 统计中总数来自服务端筛选结果；待认领、调查中及 SEV1 数量明确限定为当前页。
- 样式采用本地系统字体，运行时无需外部字体服务。

登录通过 `/auth/login` 获取短期令牌；退出调用 `/auth/logout` 撤销服务端会话。业务管理可配置角色默认/自定义权限、查看账号锁定与失败次数、解锁及撤销账号全部会话。
