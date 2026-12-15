# 真实Prometheus演示业务接入

本轮部署原生Windows Prometheus与独立Java演示服务，验证真实采集和真实JVM指标进入OnCall恢复验证。演示服务不是用户生产业务；不声称已经接入SkyWalking OAP、Loki或真实生产流量。

## 本地组件

- 演示服务127.0.0.1:18081，提供订单示例接口、健康和Prometheus指标。堆内存、线程数、CPU均来自真实JVM ManagementFactory。
- Prometheus127.0.0.1:19090，每5秒抓取演示服务，保留2天且限制256MB本地数据。
- Prometheus仅下载官方固定Windows发行包并校验SHA256；无需改变Docker宿主网络，两个进程均只监听loopback。

使用scripts/demo-service-local.ps1和scripts/prometheus-local.ps1管理start/stop/status；Prometheus首次prepare下载官方包，状态文件与二进制保存在.local目录。启动核验PID、可执行路径、启动时间与参数，不终止其他进程。

> `demo-service/` 与 `scripts/demo-service-local.ps1` 是维护者本机的验证装置，按 [发布清单](RELEASING.md) 第 4 节**故意不入库**。想复刻这条链路需要自己按 `demo-service/README.md` 的描述准备等价服务；仓库内可直接运行的是 `scripts/prometheus-local.ps1`。

## 受控故障

演示服务正常时GET /api/orders为200。只有持本机随机令牌的人可以显式调用POST /control/fault，将固定8个演示线程置于等待，业务返回503；POST /control/recover释放这些线程并恢复业务。线程有界，不执行Shell/SQL或生产修复，不让CPU持续满载。

令牌保存于忽略目录.local/demo-service/control-token.txt，不进入报告。OnCall只调用登记后的指标读取端点，故障和恢复控制由隔离验收脚本显式模拟人工操作，不能接入自动修复工具白名单。

## 验收流程

scripts/prometheus-business-real-smoke.mjs使用独立H2、临时账号、18101端口与关闭通知的配置：

1. 读取真实基线线程数，将阈值设为基线+4。
2. 显式开启8线程压力，确认业务503、Prometheus实际抓取升高。
3. 创建隔离Incident与已批准工单，记录人工处置后等待完整30秒窗口；恢复验证应FAIL，恢复请求被拒。
4. 显式解除故障，确认业务200与真实线程数下降；重新记录处置并等待完整窗口。
5. 新验证PASS，保存来源、单位、样本时间及Evidence ID，完成工单与Incident关闭。

验收不会向正式MySQL注入告警，不发送企业微信群消息。演示故障结束后恢复正常，隔离应用退出，演示服务与Prometheus保留运行便于后续查看。

## 时间精度

Prometheus以毫秒保存时间；恢复窗口在创建时对齐毫秒，连接器使用精确十进制秒请求与解析，查询边界严格受控。不能用整秒截断后的样本冒充请求窗内数据，也不放宽连续间隙或恢复阈值来获得PASS。

## 范围

此次证明真实Prometheus抓取、真实演示JVM异常与恢复、OnCall历史指标查询和恢复关闭守卫。指标覆盖仍是现有三个白名单选择器；生产服务指标语义、业务SLO阈值、告警规则管理、Trace/Logs和运营压测需后续独立接入。
