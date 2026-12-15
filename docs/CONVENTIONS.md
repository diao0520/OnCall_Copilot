# 项目规范约定

本文是 OnCall Copilot 的目录结构、命名与个人文件边界约定，作为 PR 评审与新增代码的基准。与 [CONTRIBUTING.md](../CONTRIBUTING.md)（提交信息与验收命令）配合使用：本文管"东西放哪、叫什么"，CONTRIBUTING 管"怎么验、怎么提"。

> 口径来源：参考仓库 `low-code-generate-platform` 的 README 骨架 + 若依（RuoYi-Vue）的目录与分包习惯。**不改变**本项目已有的架构决策（[ADR-0001](ADR/0001-architecture-style.md) 模块化单体、[ADR-0002](ADR/0002-data-access-technology.md) JdbcTemplate），只在目录和命名层面向若依靠拢。与若依的差异见第 2 节。

---

## 1. 总体原则

1. **按业务域分包，不按技术层分包**。后端不设全局 `controller/` `service/` `mapper/`，每个业务域自包含控制、服务、仓储与模型。
2. **一个事物只有一个家**。同一份逻辑、同一张表的写入只有一个归属域；跨域通过接口调用，依赖方向受基线约束。
3. **新增优先于搬迁**。已有代码不符合本文时，新代码按本文写；存量列在第 9 节"现状偏差"，单独整改，不在功能 PR 里顺手大改。
4. **本机文件不进仓库**。凭据、运行日志、压测原始数据、IDE 配置、个人草稿走 `.gitignore` 或 `.local/`。

---

## 2. 与若依的对照与显式差异

| 维度 | 若依（RuoYi-Vue） | 本项目 | 说明 |
|---|---|---|---|
| Maven 模块 | `ruoyi-admin` / `framework` / `system` / `common` / `quartz` / `generator` 六模块 | `oncall-common` + `alert-service` 两模块 | 有意不同：ADR-0001 是模块化单体，不拆六模块 |
| 后端分包 | `com.ruoyi.<业务>.{controller,service,mapper,domain}` 技术层 | `io.oncall.alert.<域>` 业务域优先 | 保留域分包；域内文件多时再拆 `api/internal/web` 等子包 |
| 启动类所在 | `ruoyi-admin` 模块根部 | `alert-service` 的 `io.oncall.alert.OnCallApplication` | 根包只允许这一个类，由 `java-module-overrides.txt` 归入 `platform` |
| 公共模块 | `ruoyi-common` 含工具、常量、注解、异常 | `oncall-common` 仅 `ApiResponse`、`BusinessException` | 其余工具在 `platform` 域；不强行搬成若依的 `common` 工具集 |
| 前端目录 | `src/{api,assets,components,directive,layout,plugins,router,store,utils,views}` | `src/{api,assets,components,layouts,plugins,router,stores,types,utils,views}` | **沿用复数的 `layouts/`、`stores/`**，不为单复数做大面积改名；新增目录沿用项目现状 |
| 页面组织 | `views/<菜单目录>/index.vue` | 目前 7 个页面平铺在 `views/` | 目标按若依式 `views/<域>/index.vue`，现有文件列入第 9 节整改 |
| 提交规范 | 自定义（如 `feat: xxx`） | Conventional Commits 中文描述 | 见 [CONTRIBUTING.md](../CONTRIBUTING.md) |

---

## 3. 后端约定

### 3.1 模块与包结构

```text
alert-service/src/main/java/io/oncall/alert/
├─ OnCallApplication.java        # 唯一允许留在根包的类
├─ analytics/                    # 运营统计与成本（已拆 api / internal / web）
├─ diagnosis/                    # 诊断任务、报告、Graph（含 model/）
├─ incident/                     # 事件聚合、状态机、关联、Owner 路由
├─ ingest/                       # 告警接入、Webhook、SkyWalking 适配
├─ knowledge/                    # 文档入库、切片、检索、向量（含 vector/）
├─ llm/                          # 模型提供方适配
├─ messaging/                    # Outbox、RocketMQ、死信重放
├─ notification/                 # 通知通道、频控、静默（含 internal/）
├─ platform/                     # 跨切面：追踪、上下文、配置、数据源
├─ policy/                       # 规则、依赖抑制、维护静默
├─ postmortem/                   # 复盘与知识回灌
├─ recovery/                     # 恢复验证与关闭约束
├─ reliability/                  # 可靠性动作与审计
├─ security/                     # 认证、授权、范围访问
├─ tickets/                      # 审批与工单
└─ tools/                        # 只读工具协议与 Evidence（含 connectors/）
```

- 新增业务域时建一级子包，域名用单数、全小写、单词直接拼接（如 `postmortem`、`reliability`），不用复数、不用下划线。
- 域内文件少于约 15 个时**平铺**；出现明确对外边界或实现细节较多时，再按 `api/`（对外接口与模型）、`internal/`（仅本域使用）、`web/`（HTTP 控制器）拆子包，参照 `analytics`。小范围子能力用域内子包，如 `knowledge/vector/`、`diagnosis/model/`、`tools/connectors/`。
- 禁止在 `io.oncall.alert` 根包新增类；确需例外时在 `alert-service/src/test/resources/architecture/java-module-overrides.txt` 登记并写明原因。

### 3.2 类命名

| 角色 | 规则 | 示例 |
|---|---|---|
| HTTP 入口 | `<名词>Controller` | `IncidentController` |
| 业务服务 | `<名词>Service`（也可按职责命名，如 `IncidentAggregator`） | `RecoveryClosureService` |
| 数据访问 | `<名词>Repository` | `IncidentRepository` |
| 配置属性 | `<名词>Properties` | `RecoveryProperties` |
| 装配类 | `<域>Configuration` | `PostmortemConfiguration` |
| 模型集合 | `<域>Models` 或独立 record/class | `TicketModels` |
| 状态枚举 | `<名词>Status` | `WorkOrderStatus` |
| 后台任务 | `<名词>Worker` | `PostmortemPublishWorker` |

- 同一概念不出现两套拼写（如 `OwnerRouting` 与 `OwnerRoute` 不能并存）。
- 公共工具（摘要、错误体、上下文）放 `platform`；仅本域使用的辅助类留在域内。

### 3.3 依赖与边界

- 依赖方向与 SQL 表归属由机器检查，基线在 `alert-service/src/test/resources/architecture/`：

  | 文件 | 作用 |
  |---|---|
  | `java-dependency-baseline.txt` | 存量跨模块依赖与环的基线，只减不增 |
  | `java-module-overrides.txt` | 不按包推断的归属例外（当前只有 `OnCallApplication=platform`） |
  | `sql-ownership-baseline.txt` | 存量跨模块 SQL 写违规基线 |
  | `table-ownership.txt` | 每张表归属唯一业务域 |

- 跨域读走拥有域暴露的接口/服务；跨域写只能经拥有域提供的写入口，不能直接写别的域的表（新增违规会让 `ArchitectureTest`、`SqlOwnershipTest` 失败）。
- 禁止引入 ORM/MyBatis/jOOQ（ADR-0002）；数据访问用 `JdbcTemplate` 并收口在 Repository/写入口内。
- 构造器注入，不用字段注入；配置项走 `@ConfigurationProperties` 对应的 `*Properties`。

### 3.4 异常与响应

- 抛业务错误用 `BusinessException`；需要附加上下文时用带 `details` 的构造器。
- Controller 统一返回 `ApiResponse`；不把内部异常文本直接透给前端。

### 3.5 数据库迁移

- 路径：`alert-service/src/main/resources/db/migration/common/` 放跨库脚本，`mysql/` 放 MySQL 专属脚本。
- 命名：`V<N>__snake_case.sql`，版本号全局递增，当前到 `V60`；**已发布的迁移文件不改**，修正靠新版本。
- 新表要在 `table-ownership.txt` 登记归属域；表名 snake_case，字段名 snake_case。

### 3.6 测试

- 测试放在 `alert-service/src/test/java/io/oncall/alert/<域>/`，与生产代码同域；类名 `<被测对象>Test` 或 `<场景>FlowTest`。已知架构门禁测试（`ArchitectureTest`、`SqlOwnershipTest` 等）可在根包保留。
- 依赖真实外部环境（模型、RocketMQ、Milvus、MySQL）的用例默认必须跳过，用 `@EnabledIfEnvironmentVariable` 控制，例如 `@EnabledIfEnvironmentVariable(named = "ONCALL_REAL_MODEL_TEST", matches = "true")`（见 `DiagnosisToolPlanRealTest`）。普通测试不得依赖外网或本机端口。
- 断言失败时写清期望与实际；不为了通过放宽断言或删用例。

---

## 4. 前端约定

### 4.1 目录

```text
oncall-web/src/
├─ main.ts / App.vue
├─ api/          # 后端接口封装，一个领域一个模块，与单测同目录
├─ assets/styles/# 全局样式；Element Plus 覆盖集中 element-ui.css
├─ components/   # 按业务域分组的子组件（diagnosis/incident/knowledge/management/postmortem/ticket）
├─ layouts/      # 应用外壳（沿用复数）
├─ plugins/      # 应用级插件（图标全局注册）
├─ router/       # 路由表、路径解析、导航项，统一从 @/router 引用
├─ stores/       # Pinia setup store，跨组件共享状态（沿用复数）
├─ types/        # 共享领域类型
├─ utils/        # 无状态纯函数
└─ views/        # 路由级页面
```

### 4.2 命名与组织

- 路由级页面：目标 `views/<域>/index.vue`，域用 kebab-case（如 `views/incidents/index.vue`、`views/work-orders/index.vue`、`views/login/index.vue`）。新增页面按此写；现有平铺文件见第 9 节。
- 子组件：`components/<域>/<名词>Panel.vue` 等，按业务域归目录，不按 UI 控件类型归。
- `api/` 文件：领域名 + kebab-case；有子能力时加域前缀，如 `diagnosis-graph.ts`、`knowledge-vector.ts`；`client.ts` 为通用 fetch 封装。
- store：`stores/<领域>.ts`，导出的 hook 命名 `use<领域>Store`。
- 测试：与被测模块同目录、命名 `<module>.test.ts`（Vitest）；端到端用例在 `oncall-web/e2e/<页面>.spec.ts`（Playwright）。
- URL 使用 hash 路由；路由与 URL 拼装统一走 `@/router`，不在组件里手写 `#/...`。

### 4.3 代码与样式

见 [CONTRIBUTING.md](../CONTRIBUTING.md) 的"前端"一节（`<script setup lang="ts">`、全局注册 Element Plus 与图标、样式覆盖集中、状态放 `@/stores`），此处不重复。

---

## 5. 脚本与工具

`scripts/` 下文件命名 kebab-case：

| 类型 | 后缀/前缀 | 示例 |
|---|---|---|
| Node 冒烟脚本 | `*-smoke.mjs` | `recovery-real-smoke.mjs` |
| 评测/对比脚本 | `<主题>-eval*.mjs` | `diagnosis-eval.mjs` |
| 本机 PowerShell | `*-local.ps1`、`setup-*.ps1`、`verify-*.ps1`、`dev.ps1` | `backend-local.ps1` |
| 脚本单测 | `<脚本名>.test.mjs`，与脚本同目录 | `diagnosis-eval.test.mjs` |

本机专属工具（依赖本机端口、进程、已装软件）不进仓库，由 `.gitignore` 排除：`scripts/capacity-*.mjs`、`scripts/capacity-*.ps1`、`scripts/install-docker-desktop.ps1`。

---

## 6. 文档与决策

- `docs/` 顶层设计文档：全大写 kebab-case 的 `.md`（如 `ARCHITECTURE.md`、`BUSINESS-MONITORING.md`）；子目录小写：`ADR/`、`database/`、`evals/`、`images/`、`verification/`。
- ADR 文件 `docs/ADR/NNNN-kebab-title.md`，状态取 `Proposed` / `Accepted` / `Superseded`；被取代不删旧文件，在新 ADR 写 `Supersedes: ADR-XXXX` 并把旧文件状态改为 `Superseded by ADR-YYYY`。
- 现状文档与目标文档分开；历史记录不改写，更正就在顶部加"口径更新"并指向新文档；文档里的统计数字必须能用明确命令复现（细节见 [docs/README.md](README.md) 第 6 节）。
- 新增文档同步更新 [docs/README.md](README.md) 索引；改行为同步改文档；文档内相对链接必须可点。
- 命名与规范本身不写 ADR（可逆、无备选方案之争），写在本文件；涉及架构取舍的才进 ADR。

---

## 7. 个人文件与本机文件边界

**仓库只保留模板，本机文件一律不进版本库：**

| 文件/目录 | 处理 | 状态 |
|---|---|---|
| `.env.example`、`.env.compose.example` | 提交，值留空 | 已有 |
| `.local/.env`、`.local/.env.compose`、`.local/.env.mq-validation` | 本机文件一律放 `.local/`；忽略，禁止改成可提交 | 已收进 `.local/` |
| `.local/`、`**/.local/` | 本机日志、测试报告、临时凭据；已忽略 | 已有 |
| `.idea/`、`.vscode/`、`*.log`、`.DS_Store` | 忽略 | 已有 |
| `target/`、`**/target/`、`oncall-web/dist/`、`coverage/`、`test-results/`、`playwright-report/`、`**/.build-*/` | 构建与测试产物，忽略 | 已有 |
| `docs/verification/**/*-raw.zip` | 压测原始数据体积大，本地留存 | 已有 |
| `demo-service/`、PRD 草稿 `OnCall_Copilot_智能运维告警助手_PRD_详细版_V2.0.md` | 本机素材，忽略 | 已有 |

- 个人邮箱 `xjx040520@outlook.com` 已在 `CITATION.cff`、`SECURITY.md`、`pom.xml` 三处公开，保持一致，不新增其他个人联系方式。
- 文档与代码里不写本机绝对路径（`C:\Users\...`、`E:\...`）；需要示例时写 `<REPO_ROOT>` 或相对路径。
- 新增需要忽略的本机文件类型时，改 `.gitignore` 并在此表补一行。

---

## 8. 提交与评审

- 提交信息用 Conventional Commits、中文描述；`type`、`scope`、示例见 [CONTRIBUTING.md](../CONTRIBUTING.md)。
- 提交前 `git status --short` 逐行看，确保没有 `.local/.env*`、构建产物、本机绝对路径或压测原始数据混入。
- 验收命令以 CONTRIBUTING 为准：后端 `.\mvnw.cmd -B -pl alert-service -am test`（Linux/macOS 用 `./mvnw`），前端 `npm run typecheck && npm run lint && npm run test && npm run build`，E2E `npx playwright test`。涉及架构或 SQL 归属的改动必须让 `ArchitectureTest`、`SqlOwnershipTest` 通过。

---

## 9. 现状偏差清单（待整改，不在本次动代码）

以下是当前代码与本文目标不一致的存量项，按优先级排列；整改单独提交，不与功能改动混在一起：

1. **`docs/` 顶层 43 个 `.md` 平铺**：目标按 `architecture/`、`features/`、`operations/`、`verification/` 分类。改动会牵动大量相对链接，放到发布后再做。

已完成项（不再是偏差）：`views/` 已迁到 `views/<域>/index.vue` 并更新路由懒加载引用；`api/graph.ts` 已改名 `diagnosis-graph.ts`（同步 `diagnosis-graph.test.ts` 与引用）；`.env`、`.env.compose`、`.env.mq-validation` 已收进 `.local/`，根目录只留 `*.example`，脚本与文档已同步；根包只剩 `OnCallApplication` 一个类；`java-dependency-baseline.txt` 仅注释、无存量违规；`oncall-common` 只保留 `ApiResponse`、`BusinessException` 是预期状态。

---

## 10. 新增代码检查清单

- [ ] 放对了域，没有往根包加类。
- [ ] 类名、文件名符合第 3–6 节命名。
- [ ] 跨域只走接口；没有直接写别的域的表；新增表已登记 `table-ownership.txt`。
- [ ] 数据库变更在 `common/` 或 `mysql/` 新增 `V<N>__...sql`，没改旧迁移。
- [ ] 前端页面/组件/接口/单测位置与命名符合第 4 节。
- [ ] 没有提交 `.env`、构建产物、`-raw.zip`、本机绝对路径。
- [ ] 新增文档已进 [docs/README.md](README.md) 索引；行为变化已同步文档。
- [ ] `git status` 干净；验收命令全部通过。
