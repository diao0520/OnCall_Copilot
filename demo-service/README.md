# 本机 JVM 监控演示服务

该服务用于真实 Prometheus 采集联调，指标来自当前 JVM 的 ManagementFactory，不返回预先编造的历史数据。它是隔离演示业务，不代表用户生产服务。

- GET /metrics：堆内存使用字节、当前活跃线程数、有效时的进程 CPU 比率。
- GET /api/orders：正常 200，人工打开线程压力后 503。
- GET /health：正常 UP，压力期间 DOWN。
- POST /control/fault：人工演示控制，固定创建 8 个等待闩锁的线程，不忙循环、不执行命令。
- POST /control/recover：人工解除闩锁并回收压力线程。
- GET /control/status：核对当前压力状态。

全部仅监听 127.0.0.1:18081。控制接口要求 X-Demo-Token，随机令牌位于忽略目录 .local/demo-service/control-token.txt，不要把令牌复制到文档或聊天。

PowerShell 7 使用 scripts/demo-service-local.ps1 -Action start|stop|status。脚本使用 JDK21 编译，无第三方依赖；进程归属校验包含 PID、可执行路径、开始时间、类路径和端口。占用端口时拒绝启动，不停止其他服务。

故障请求只接受空正文、{}或 {"mode":"thread-pressure"}，恢复请求只接受空正文或{}。重复故障请求不会额外创建线程。OnCall 平台不能自动调用这些写控制接口，验收脚本代表明确的人工演示动作。

测试：Node22运行 demo-service/monitor-demo.test.mjs，在独立18082端口完成16项HTTP、权限、边界和真实线程增减检查，结束关闭测试进程。首次编译检查发现缺失统一响应函数，修复后重跑通过，日志保留在.local/demo-service-tests-green.log。

Prometheus使用原生Windows进程抓取loopback，不需要把演示端口绑定0.0.0.0。联调阈值应在几次HTTP请求及抓取后读取稳定线程基线，再选基线加4；受控故障增加8个真实线程，恢复后等待整个观测窗口，而不是只看到一次健康UP就宣称PASS。
