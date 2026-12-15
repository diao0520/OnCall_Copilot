# 真实业务监控接入

更新日期：2026-11-13。当前交付为受控业务指标查询、恢复验证及隔离验收脚本。用户尚未提供外部业务端点，因此生产业务、SkyWalking OAP、Loki 和自动告警接入均未完成。

## 指标契约

| 选择器 | 单位 | 固定计算 |
|---|---|---|
| HTTP_REQUEST_RATE | requests/s | HTTP 请求计数的 1 分钟 rate，再按服务求和 |
| HTTP_ERROR_RATIO | ratio | 5xx rate / 全部请求 rate，阈值 0～1；1% 写 0.01 |
| HTTP_P99_LATENCY_MS | ms | 累积直方图 rate 按 le 汇总后计算 P99，再从秒换算毫秒 |

保留 HEAP_USED_BYTES、THREAD_COUNT、PROCESS_CPU_LOAD。所有查询必须同时匹配 application 和 environment，避免跨环境混算。业务指标排除 /actuator、/actuator/*、/metrics、/health、/healthz。指标标签及查询由服务端白名单构造，用户和模型不能提交任意 PromQL。

业务应用需暴露 Micrometer 兼容的 http_server_requests_seconds_count；P99 另外需要 http_server_requests_seconds_bucket 累积直方图。只有 count/sum 无法计算 P99。application 对应登记的 externalServiceName（未填则用 service），environment 对应登记环境。不能同时在应用与采集端赋予互相冲突的环境标签。

Spring Boot 可使用下列业务应用配置（需已安装 Actuator 与 Prometheus registry，并按应用自身权限保护抓取端点）：

~~~properties
management.metrics.tags.application=order-service
management.metrics.tags.environment=prod
management.metrics.distribution.percentiles-histogram.http.server.requests=true
management.endpoints.web.exposure.include=health,prometheus
~~~

也可在 Prometheus static_configs.labels 中补充 application/environment。旧演示服务没有 environment 标签，需通过 scripts/demo-service-local.ps1 先 stop 再 start 重新编译启动；否则新查询将无数据。现有历史样本不会被补写。

## 登记与诊断

先启用 ONCALL_TOOLS_ENABLED，ONCALL_TOOLS_ALLOWED_HOSTS 仅列出批准的明确 IP，同时配置服务/环境访问范围。管理员调用 POST /api/v1/tool-targets，登记 service、environment、displayName、enabled=true、provider=HTTP、metricsUrl（Prometheus 基址）、externalServiceName。更新必须带 expectedVersion，保留现有 tracesUrl/logsUrl/healthUrl。

~~~json
{
  "service": "order-service",
  "environment": "prod",
  "displayName": "订单服务生产环境",
  "enabled": true,
  "provider": "HTTP",
  "metricsUrl": "http://192.0.2.10:9090",
  "externalServiceName": "order-service"
}
~~~

上述地址是文档示例，须换成实际批准 IP。不要把密码或令牌放进 URL。当前连接器未支持监控端点独立凭据，需通过现有受控网络或只读网关接入，不能为了接入而暴露未保护的监控服务。

诊断仍在预算内选择 query_metrics；远程目标根据告警标题固定选择线程、内存、CPU、P99 或请求速率，其他主题默认错误率。一次诊断仅查询选中的一个指标，未实现模型任意参数规划或多指标自动覆盖。SELF 保留 JVM 当前快照；直接请求 SELF 业务指标返回 NOT_CONFIGURED。

恢复规则页面已提供三个业务选项并自动填写单位。采样间隔由规则透传给 query_range，范围 5～1800 秒，连续性/覆盖率及 100 样本上限仍由原规则约束。采集频率应足以支撑所设间隔。HTTP rate 使用滚动 1 分钟窗口，处置后应额外等待 1 分钟历史错误退出窗口，再覆盖完整恢复窗口；配置 30 秒恢复窗口不会缩短 rate 的回溯范围。P99 是直方图桶插值估计值。

错误率在有请求且无 5xx 时为 0；无请求、缺样本、NaN 不补 0。业务 NaN 点丢弃，全部无有效点时返回 PARTIAL/TOOL_NO_DATA，恢复验证保持 UNKNOWN；比例越界、Infinity、负数拒绝。失败样本仍可判 FAIL，PASS 必须满足完整连续性。

## 验证与限制

- node demo-service/monitor-demo.test.mjs：隔离 18082 端口，验证真实 JVM 和 HTTP 计数/直方图，18 项通过（`demo-service/` 故意不入库，见 [发布清单](RELEASING.md) 第 4 节；需自备该目录与 `scripts/demo-service-local.ps1`）。
- node scripts/http-monitoring-real-smoke.mjs：隔离 18083/19092，校验 Prometheus 二进制 SHA 后验证无流量、正常请求、故障、完整速率窗恢复与环境隔离；报告在 docs/verification/http-monitoring-real-smoke.json。
- 本次真实 Prometheus 验收为 BLOCKED：本地已有 ZIP 为 0 字节，缺少 release.json/二进制；下载官方固定版本包时 DNS 无法解析 release-assets.githubusercontent.com。未获得真实 Prometheus 通过结果。依赖准备后可复跑上项命令。
- Prometheus 依赖可使用 scripts/prometheus-local.ps1 -Action prepare 准备，之后运行隔离验收脚本，无需启动常驻 Prometheus。原有 JVM 闭环脚本 scripts/prometheus-business-real-smoke.mjs 仍单独保留。
- 查询协议测试使用 HTTP 契约桩，恢复流程集成测试使用隔离 H2/受控样本；这些通过不能替代外部业务实测。
- 告警仍通过既有签名入口接收；未新增 Prometheus 告警规则到 OnCall 的自动转发。Trace/Logs 未配置时继续返回 NOT_CONFIGURED。

计算依据：[Prometheus rate 与 histogram_quantile](https://prometheus.io/docs/prometheus/latest/querying/functions/)、[Micrometer Prometheus timer](https://docs.micrometer.io/micrometer/reference/implementations/prometheus.html)。

最终开发验证：后端定向 119 项（0 失败/错误/跳过）及打包通过，前端构建、103 项单测、ESLint 与本轮文件格式检查通过；未重新测量全局覆盖率。详见 [开发验证记录](verification/business-monitoring-development.json)。
