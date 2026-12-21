# 参与贡献

感谢你考虑为本项目贡献代码。本文说明本地开发、提交规范与验收标准。

## 先读这些

- [README.md](README.md) —— 项目定位、已实现范围与本地启动步骤
- [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) —— 模块划分与依赖方向
- [SECURITY.md](SECURITY.md) —— 报告漏洞的私有渠道（**不要开公开 issue**）
- [docs/CONVENTIONS.md](docs/CONVENTIONS.md) —— 目录结构、命名与个人文件边界约定

## 环境准备

| 组件 | 版本 | 说明 |
| --- | --- | --- |
| JDK | 21 | 后端编译与运行；RocketMQ Broker 可用 JDK 17 |
| Node.js | 22.23.2（见 `.nvmrc`） | `oncall-web` 要求 `>=22.12.0 <23 \|\| >=24.0.0` |
| Maven | 3.9+ | 仓库自带 wrapper，用 `./mvnw` 即可，无需本机安装 |
| MySQL | 8.0 | 本地默认用专用库与账号 |
| RocketMQ | 5.x | 可选，仅消息可靠性相关功能需要 |

PowerShell 7 是首选的终端。首次准备依赖：

```powershell
./scripts/prepare-rocketmq.ps1
node scripts/setup-mysql.mjs      # 管理员密码只在本机交互输入
```

启动与停止见 README 的「启动」章节。`.local/.env` 从 `.env.example` 复制后填写（或由 `node scripts/setup-mysql.mjs` 生成），**该文件已被忽略，不要提交**。

## 开发流程

1. 从 `main` 拉出分支，命名建议 `feat/xxx`、`fix/xxx`、`docs/xxx`。
2. 改动尽量小且聚焦，一个提交解决一件事。
3. 提交前本地跑通下面的「验收标准」。
4. 发起 PR 时说明：改了什么、为什么改、怎么验证的。涉及界面的附截图。

## 提交信息规范

采用 Conventional Commits，**中文描述**，与仓库历史保持一致：

```
<type>(<scope>): <中文描述>

<可选正文：为什么这么改，以及取舍>
```

`type` 取值：`feat`、`fix`、`refactor`、`perf`、`test`、`docs`、`chore`、`build`、`ci`。
`scope` 常用：`alert`、`diagnosis`、`knowledge`、`tickets`、`recovery`、`postmortem`、`web`、`common`、`scripts`、`docs`、`git`。

示例：

```
feat(knowledge): 支持文档版本回滚与索引重建
fix(web): 修复筛选条件切换后分页未重置
```

## 验收标准

提交 PR 前，以下命令必须全部通过。

### 后端

```powershell
# Windows
.\mvnw.cmd -B -pl alert-service -am test
# Linux / macOS
./mvnw -B -pl alert-service -am test
```

### 前端

```powershell
cd oncall-web
npm run typecheck     # vue-tsc --noEmit
npm run lint          # eslint .
npm run test          # vitest run
npm run build
```

### 端到端

```powershell
cd oncall-web
npx playwright test
```

e2e 默认使用系统 Edge（`channel: 'msedge'`），并自动拉起 `vite --port 4173`。全部用例基于 mock 接口，**不需要启动后端与数据库**。

## 代码约定

### 后端

- 依赖方向必须遵守 `alert-service/src/test/resources/architecture/` 下的基线文件；`ArchitectureTest` 会在越界时失败。
- 数据库变更走 Flyway：`db/migration/common/` 放跨库脚本，`db/migration/mysql/` 放 MySQL 专属脚本，**不要修改已发布的迁移**，新增版本号。
- 跨模块调用通过接口，不要在 `alert-service` 里直接依赖另一个模块的内部实现。
- 抛出业务异常用 `BusinessException`，需要附加上下文时用携带 `details` 的构造器。

### 前端

- 组件用 `<script setup lang="ts">`，`strict` 模式下不允许隐式 `any`。
- **Element Plus 与图标均为全局注册**：模板直接写 `<el-button>`、`<el-icon-user />`，不要再写 `import { ElButton } from 'element-plus'`（`noUnusedLocals` 会让多余 import 直接编译失败）。
- Element Plus 的样式覆盖**集中写在** `oncall-web/src/assets/styles/element-ui.css`，不要散落在各组件的 scoped style 里。
- 路由与 URL 拼装统一走 `@/router`，不要在组件里手写 `#/...`。
- 会话与列表状态放 `@/stores`（Pinia），不要在组件间传 `authorization` 之外的状态。

### 通用

- 新增或修改行为时同步更新对应文档；已入库的文档见 [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md) 等，`docs/` 下的完整清单可用 `git ls-files docs` 查看。
- 不要提交 `.local/.env*`、执行产物、容量压测原始数据与本机绝对路径。
- 提交前确认 `git status` 里没有意外文件。

## 不接受的改动

- 引入与现有依赖重复的库（例如已有 fetch 封装时再加 axios），除非在 PR 里说明收益。
- 为了让测试通过而放宽断言或跳过用例。
- 大范围的格式化噪音提交（换行符由 `.gitattributes` 统一处理）。

## 许可证

提交贡献即表示你同意以 [MIT + NO CLAUDE License (MITNC-1.0)](LICENSE) 授权你的贡献。
