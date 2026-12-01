# 本机 Prometheus

用于受控演示服务的真实指标采集。Prometheus 使用官方 Windows amd64 3.16.0 包，直接抓取 127.0.0.1:18081，避免 Docker 与宿主 loopback 网络可达性假设。

运行 scripts/prometheus-local.ps1 -Action prepare 下载并验证官方 SHA256；start、status、stop 管理归属明确的本项目进程。仅监听 http://127.0.0.1:19090，抓取间隔5秒、超时3秒，TSDB保留2天且上限256MB，GOMEMLIMIT256MiB、GOMAXPROCS2。管理写入与远程写接收接口未开启。

prepare会验证下载包及解压后二进制，解压路径必须位于项目指定版本目录。start拒绝占用端口，不停止其他服务。stop保留历史指标数据，不递归删除任何目录。

来源：[官方发行包与SHA256](https://prometheus.io/download/)、[命令行配置](https://prometheus.io/docs/prometheus/latest/command-line/prometheus/)。3.16.0发布于2026-11-04；本机固定包SHA256为89c03c2f24400fb58668440b6d7226f68564acda27d657e77acfbda42be32cb3。

当前仅承诺真实Prometheus采集本地演示JVM，不代表生产业务监控已接入。正式告警通知、SkyWalking和Loki配置不受此脚本修改。
