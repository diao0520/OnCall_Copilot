# OnCall Copilot 前端

第一阶段的 Vue 3 / TypeScript / Vite 事件工作台：账户登录、服务/环境/状态筛选、分页、事件详情、关联告警、时间线，以及确认认领、开始调查、标记缓解。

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

## 验证

```powershell
npm run build
npm run lint
npm run test:coverage
npm run e2e
```

构建包含 vue-tsc 类型检查。单元测试覆盖 API 客户端的错误处理、取消请求、认证编码、JSON 写请求及筛选参数；覆盖率门禁针对 src/api.ts，不代表整个 UI 的覆盖率。Playwright 使用系统 Edge 无头浏览器，验证登录、事件详情、状态操作、退出、空状态和移动端布局。端到端测试通过拦截请求提供测试数据，尚不能代替真实后端联调；应用运行时不会注入这些数据。其他系统可将 playwright.config.ts 中 channel 改为已安装的浏览器，或安装 Playwright Chromium。

## 认证与行为边界

- Basic 凭据仅保存在当前页面内存，不写 localStorage、Cookie 或 URL，刷新后重新登录。部署时通过 HTTPS 与后端同源提供页面；开发代理用于本机联调。
- 写请求携带 X-OnCall-Client: web，状态操作提交 expectedVersion 与处理理由。401 返回登录页，409 自动更新详情并提示检查最新状态。
- 未实现的恢复验证、工单、AI 诊断、知识库功能不会显示为可操作入口。MITIGATED 不提供直接恢复或关闭按钮。
- 统计中总数来自服务端筛选结果；待认领、调查中及 SEV1 数量明确限定为当前页。
- 样式采用本地系统字体，运行时无需外部字体服务。
