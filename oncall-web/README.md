# OnCall Copilot 前端

第一阶段的 Vue 3 / TypeScript / Vite 事件工作台：账户登录、服务/环境/状态筛选、分页、事件详情、关联告警、时间线，以及确认认领、开始调查、标记缓解。

## 目录结构

源码按 Vue 社区通行方式分层，跨层引用统一使用 `@/` 别名（指向 `src/`）：

```
src/
├── main.ts                     应用入口：创建应用、挂载路由、Element Plus 与图标
├── App.vue                     根组件，只渲染 <router-view />
├── router/                     路由定义与地址解析
│   ├── index.ts                路由表、守卫、parseRoute；引用方式：`@/router`
│   ├── paths.ts                WorkspaceRoute 类型、routePath、routeLocation
│   └── navigation.ts           侧边栏导航项与标题
├── stores/                     跨组件共享状态（Pinia setup store）
│   ├── session.ts              会话令牌与登录错误（仅内存）
│   ├── auth.ts                 登录、登出、会话失效
│   └── incidents.ts            事件列表、筛选条件、分页与统计
├── layouts/
│   └── DefaultLayout.vue       应用外壳：侧边栏、顶栏、多标签页、router-view
├── plugins/                    应用级插件
│   └── elementIcons.ts         图标全局注册（前缀 ElIcon）
├── api/                        后端接口封装，一个领域一个模块
│   ├── client.ts               fetch 封装、ApiError、createApi、errorMessage
│   ├── auth.ts                 登录与登出
│   ├── diagnosis.ts            诊断
│   ├── diagnosis-graph.ts      诊断关系图
│   ├── knowledge.ts            知识库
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
└── assets/styles/              全局样式，index.css 汇总其余分片
```

测试文件与被测模块同目录，命名 `<module>.test.ts`。新增模块请沿用该分层，不要再把文件平铺到 `src/` 根下。

登录页只导入自己的 Element Plus 控件，工作区控件在首次进入工作区时注册；两者共用全局组件样式与中文配置。事件详情的业务面板按标签加载，活动时间线和关联告警各自请求、重试，切换标签时复用本次打开抽屉期间已加载的数据。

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

开发服务仅监听本机，默认地址为 http://127.0.0.1:5173。Vite 将 /api 与 /actuator 代理至 http://127.0.0.1:8080。使用后端环境变量配置的账户登录，页面没有默认口令。

若当前会话无法更改 nvm 符号链接，可为该 PowerShell 会话指定已安装版本：

```powershell
$env:Path = "$env:LOCALAPPDATA\nvm\v22.23.2;" + $env:Path
npm run dev
```

## URL 入口与验收范围

前端使用 URL 片段路由，静态部署可直接打开深链接。刷新后按现有安全策略重新认证，认证通过后回到原页面。页面切换支持浏览器后退和前进。事件列表将已应用的服务、环境、状态和页码保存在 URL，凭据仅存内存。

| PRD | 已有入口 | 范围与缺口 |
| --- | --- | --- |
| UI-01 登录与工作空间 | / | 登录、退出及业务管理中的当前身份和权限范围。 |
| UI-02 概览 | /#/dashboard | 按服务、环境和时间显示已授权的 Incident 总数、处置中和已关闭，并可跳到对应事件。按相同范围显示 SEV1/2 活跃数、未认领及最久等待时间，并链接我的工单。依赖健康仍需汇总接口。运营看板 /#/operations 另含模型成本面板：按 `cost:read` 权限控制（V66 默认仅管理员角色拥有），按模型/会话分组、1/7/30 天，估算与实际成本分列并标注，不跨币种汇总。 |
| UI-03 事件列表 | /#/incidents?service=orders&environment=prod | 九个筛选维度（状态、环境、服务、严重级别、责任人、未认领、来源、起止时间）及分页写入 URL；详情列表字段含 `IncidentView` 19 字段。剩余：列表导出与总数权限过滤的验收证据待补。 |
| UI-04 事件详情 | /#/incidents/{incidentId} | 详情支持 alerts、timeline、business、trace、relations、silences 标签；恢复验证在工单标签里。 |
| UI-05 AI 诊断 | /#/incidents/{incidentId}/diagnosis | 当前与历史诊断、进度和报告。 |
| UI-06 证据详情 | /#/incidents/{incidentId}/evidence | 复用现有诊断历史与工具证据读取路径，支持查看会话证据。 |
| UI-07 工单与审批 | /#/work-orders 或 /#/incidents/{incidentId}/tickets?workOrder={workOrderId} | 授权范围内分页、状态及仅我负责筛选。详情包含审批、工单历史和恢复操作。 |
| UI-08 知识库 | /#/knowledge 或 /#/knowledge/{documentId} | 知识上传、搜索、文档版本和索引详情。 |
| UI-09 告警管理 | /#/management/sources、/#/management/rules、/#/management/notification-channels | 已有告警源、规则和策略。通知通道可审计地暂停与恢复，查看服务端开关。机器人密钥和测试发送由部署流程管理。 |
| UI-10 可靠性 | /#/reliability | 具权人员查看最近告警/工单 Outbox、通知任务和应用隔离记录。处理死信前预览目标并填写原因；Broker 原生死信由运维工具读取。 |
| UI-11 复盘 | /#/incidents/{incidentId}/postmortems | 复盘编辑、审批、发布及索引状态。 |

## 验证

```powershell
npm run build
npm run lint
npm run test:coverage
npm run e2e
```

构建包含 vue-tsc 类型检查。单元测试覆盖 API 客户端的错误处理、取消请求、认证编码、JSON 写请求及筛选参数；覆盖率门禁针对 src/api/client.ts，不代表整个 UI 的覆盖率。Playwright 使用系统 Edge 无头浏览器，验证登录、事件详情、状态操作、退出、空状态和移动端布局。端到端测试通过拦截请求提供测试数据，尚不能代替真实后端联调；应用运行时不会注入这些数据。其他系统可将 playwright.config.ts 中 channel 改为已安装的浏览器，或安装 Playwright Chromium。

## 认证与行为边界

- Bearer 令牌仅保存在当前页面内存，不写 localStorage、Cookie 或 URL，刷新后重新登录。部署时通过 HTTPS 与后端同源提供页面；开发代理用于本机联调。
- 写请求携带 X-OnCall-Client: web，状态操作提交 expectedVersion 与处理理由。401 返回登录页，409 自动更新详情并提示检查最新状态。
- 未实现的恢复验证、工单、AI 诊断、知识库功能不会显示为可操作入口。MITIGATED 不提供直接恢复或关闭按钮。
- 统计中总数来自服务端筛选结果；待认领、调查中及 SEV1 数量明确限定为当前页。
- 样式采用本地系统字体，运行时无需外部字体服务。


登录通过 `/auth/login` 获取短期令牌；退出调用 `/auth/logout` 撤销服务端会话。业务管理可配置角色默认/自定义权限、查看账号锁定与失败次数、解锁及撤销账号全部会话。
