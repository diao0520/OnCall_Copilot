# 部署说明

本文件说明如何在**单机或小规模内网**把 OnCall Copilot 跑起来，以及直接暴露到公网前必须补齐什么。平台默认按本地环境设计，Docker 只是让部署可复现，不改变这一前提。

本地开发（H2 快速模式、`scripts/dev.ps1`）见 [README](../README.md#获取与启动)，本文只讲部署形态。

## 形态选择

| 形态 | 适用 | 数据库 | 消息队列 |
|---|---|---|---|
| H2 快速模式 | 单人试用、看界面 | 内存/文件 H2 | 内存传输 |
| MySQL 单进程 | 团队内网试点 | MySQL 8.0 | 内存传输或 RocketMQ |
| Compose 三容器 | 可复现的部署演示 | MySQL 8.4 容器 | 内存传输 |

三种形态的应用代码相同，差异只在 profile 与环境变量。

## 一、直接运行 jar

后端产物是 Spring Boot exec jar，前端是纯静态资源，**两者分开部署**：应用不会把前端打包进 jar，也没有配置 `static-locations`。

```powershell
# 1. 构建后端
mvn -B -pl alert-service -am package -DskipTests
# 产物：alert-service/target/alert-service-0.1.0-SNAPSHOT-exec.jar

# 2. 准备数据库（本机 MySQL 8.0，账号只授予业务库权限）
#    建库建号后由 Flyway 在首次启动时自动迁移，不要手工建表。

# 3. 注入环境变量（至少这些，见 .env.example）
$env:SPRING_PROFILES_ACTIVE = 'mysql'
$env:ONCALL_DB_URL = 'jdbc:mysql://127.0.0.1:3306/oncall?connectionTimeZone=UTC'
$env:ONCALL_DB_USER = 'oncall'
$env:ONCALL_DB_PASSWORD = '<随机强口令>'
$env:ONCALL_WEBHOOK_SECRET = '<随机值>'
$env:ONCALL_ADMIN_PASSWORD = '<随机强口令>'
$env:ONCALL_OPERATOR_PASSWORD = '<随机强口令>'

# 4. 启动
java -jar alert-service/target/alert-service-0.1.0-SNAPSHOT-exec.jar
```

`application.properties` 里 `server.address=127.0.0.1`，默认只监听回环地址。要放在反代后面由外部访问，显式设 `SERVER_ADDRESS=0.0.0.0` 或具体网卡地址，并确保前面有 TLS 终止。

前端：

```powershell
cd oncall-web
npm ci
npm run build          # 产物在 oncall-web/dist
```

`dist/` 交给 nginx 托管即可。前端用 hash 路由，只需要把未知路径回退到 `index.html`；`/api` 与 `/actuator` 必须反代到后端。参考配置见 [oncall-web/nginx.conf](../oncall-web/nginx.conf)。

## 二、Docker Compose

仓库根目录的 [compose.yaml](../compose.yaml) 定义了 `mysql`、`backend`、`web` 三个服务。只想要数据库时仍可以 `docker compose up -d mysql`。

```powershell
copy .env.compose.example .local/.env.compose   # 填入随机密码，该文件已被忽略
docker compose --env-file .local/.env.compose up -d --build
docker compose --env-file .local/.env.compose ps
```

访问 `http://127.0.0.1:8081`（前端），健康检查在 `http://127.0.0.1:8080/actuator/health`。三个端口都绑定在 `127.0.0.1`，不对局域网暴露。

首次启动时 Flyway 会自动迁移到最新版本，日志里能看到 `Successfully applied N migrations`。如果后端起不来，先看 `docker compose logs backend`：最常见原因是 MySQL 健康检查没通过导致依赖未就绪，其次是 `.local/.env.compose` 漏填必填项（compose 用 `${VAR:?}` 会直接报错退出）。

想接 RocketMQ 时，把 `ONCALL_MESSAGING_MODE` 改成 `rocketmq` 并把 `ONCALL_MQ_NAMESRV` 指向容器可达的 NameServer——容器内的 `127.0.0.1` 指的是容器自己，要么用宿主网络地址，要么把 Broker 加进同一网络。

## 三、必须自己完成的加固

以下不是可选项，是把它放到公网前的准入门槛。细节见 [SECURITY.md](../SECURITY.md)。

1. **TLS 终止**：应用只提供 HTTP。用 nginx、Caddy 或云负载均衡收口，并强制 HTTPS。
2. **凭据**：`ONCALL_WEBHOOK_SECRET`、三个密码、数据库口令全部换成随机值，不要沿用示例。数据库账号不要用 root。
3. **网络边界**：`/api/v1/webhook` 只对内网或已认证来源开放，并在网关层限速；`/actuator` 不要暴露到公网。
4. **会话**：令牌只存浏览器内存，刷新即失效，这是有意设计。生产环境按需缩短有效期，并在网关层加登录失败限流。
5. **数据**：知识库与诊断证据可能包含生产数据。接入真实数据前先定留存期限与访问范围。
6. **模型出口**：诊断会把事件上下文发给所配置的模型服务商。确认对方的数据处理条款，或改用本地模型（见 [模型提供方说明](MODEL-PROVIDERS.md)）。

## 四、可观测性

- 健康检查：`GET /actuator/health`，就绪与存活用同一个端点。
- 指标：`GET /actuator/prometheus`，已暴露 Micrometer 端点，可直接被 Prometheus 抓取。
- 日志：单行文本格式，带 `requestId` 的 MDC；容器里走 stdout，由运行时收集。

## 五、升级与回滚

1. 先备份数据库：`mysqldump --single-transaction oncall > oncall-$(date +%Y%m%d).sql`。
2. 拉新镜像或换新 jar，Flyway 会在启动时执行新增迁移。**已发布的迁移不要修改**，新增版本号。
3. 回滚时把旧镜像跑起来即可；注意数据库迁移默认不回退，跨版本回滚前先确认迁移是否兼容旧代码。

## 六、单实例前提

当前 SSE 诊断事件流是**单实例**实现。多副本部署时，同一次诊断的浏览器连接可能落到没有该会话的实例上，表现为事件收不到。需要多副本时要先把 SSE 广播改成共享通道（例如 Redis pub/sub），这一点在 [架构目标](ARCHITECTURE-TARGET.md) 中列为待评审项。
