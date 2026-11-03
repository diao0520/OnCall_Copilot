# 本地与外部模型提供方

Embedding与LLM分别选择提供方，Milvus为本地向量数据库，不执行模型推理。两类模型均使用OpenAI兼容协议；部署选择只改变对应provider，不自动将本地失败转发到外部API。

## 本机部署基线

Ollama官方Windows运行时v0.40.13，官方ZIP已下载并核对GitHub资产SHA256。服务仅监听127.0.0.1:11434，运行文件与模型保存在项目.local/model-deployment。机器Ryzen7 8745H、约20GB内存、Radeon780M；当前日志选择CPU，未修改显卡驱动。模型默认qwen3-embedding:0.6b与qwen3:1.7b。单模型加载、并行1、默认context2048减少占用；耗时以实际本机响应为准。

~~~powershell
./scripts/setup-local-models.ps1
./scripts/ollama-local.ps1 -Action status
./scripts/verify-local-models.ps1
~~~

模型文件下载到本机不代表云端推理。Ollama子进程设置OLLAMA_NO_CLOUD=true；若Windows已配置127.0.0.1本机HTTP代理，仅Ollama子进程复用HTTPS_PROXY且loopback列入NO_PROXY，不更改系统代理。仅在校验PID/可执行文件/创建时间匹配后停止本项目服务，不覆盖已有11434其他服务。

## Embedding选择

ONCALL_EMBEDDING_PROVIDER=LOCAL/EXTERNAL，CUSTOM保留旧兼容配置用于既有部署和契约测试。LOCAL使用ONCALL_LOCAL_EMBEDDING_ENDPOINT/MODEL/DIMENSION/REVISION/COLLECTION；默认qwen3-embedding:0.6b的实际响应维度需验明1024。EXTERNAL使用ONCALL_EXTERNAL_EMBEDDING_ENDPOINT/API_KEY/MODEL/DIMENSION/REVISION/COLLECTION，必须HTTPS，参数由用户配置，不内置实际外部凭据。

每个provider使用独立集合及模型revision，切换后必须重新创建该profile的版本索引，不把旧向量当新模型向量。Milvus端点独立ONCALL_MILVUS_ENDPOINT，默认http://127.0.0.1:19530。ONCALL_VECTOR_ENABLED控制整体向量路径；Milvus未健康前保持false，避免无法成功的索引任务。接口支持外部API不代表已获授权自动发送资料或付费调用。

## LLM选择

ONCALL_LLM_PROVIDER=LOCAL/EXTERNAL，LOCAL端点和模型使用ONCALL_LOCAL_LLM_ENDPOINT/MODEL/API_KEY，EXTERNAL使用ONCALL_EXTERNAL_LLM_ENDPOINT/MODEL/API_KEY。ONCALL_LLM_ENABLED独立开关，未接Agent前没有公开聊天HTTP入口，ChatClient是受控后端依赖。LOCAL只允许loopback HTTP/HTTPS，EXTERNAL必须HTTPS；文档或用户请求无法覆盖端点。启用后严格选定provider，没有自动云回退。

使用qwen3:1.7b真实短回答验收时提示追加/no_think，避免thinking占满小输出上限。模型输出仅文字，ChatClient拒绝tool_calls/function_call，不执行Shell/SQL或其他写操作。输入、输出、超时、禁跳转和脱敏见LLM-PROVIDERS.md。真实外部API尚未配置或调用。

~~~powershell
./scripts/select-model-providers.ps1 -Embedding LOCAL -Llm LOCAL
# 先在本机.env填好外部配置后才可选择；脚本不输出密码
./scripts/select-model-providers.ps1 -Embedding EXTERNAL -Llm EXTERNAL
~~~

切换后重启应用，已有进程环境变量仍优先于.env；避免终端遗留旧provider导致选择不符。两个provider可独立混搭，如本地Embedding+外部LLM。禁止把外部API密钥写入源码或提交.env。

## Milvus系统前置与重启

Windows已安装WSL3.0.3，启用VirtualMachinePlatform和Linux子系统组件，其中组件返回RestartNeeded=true。不会自动重启。应先保存工作并手动重启，之后完成Docker Desktop WSL2 Linux引擎启动。Docker首次条款提示保留给用户阅读确认，不以--accept-license代替用户同意。

~~~powershell
./scripts/install-docker-desktop.ps1
# 启动Docker Desktop并确认WSL2 Linux引擎健康后：
./scripts/milvus-local.ps1 -Action prepare
./scripts/milvus-local.ps1 -Action start
./scripts/milvus-local.ps1 -Action status
~~~

Milvus固定官方v2.6.14以匹配现有2.6 REST客户端；官方Standalone compose经SHA256核验，依赖etcd与MinIO，容器名/网络隔离为oncall-milvus，只绑定本机19530/19091/19000/19001。官方示例MinIO凭据仅限本机开发，不是生产凭据；配置和卷存.local/model-deployment/milvus，默认不删除卷。数据库仍使用phpStudy，不启动原compose.yaml的MySQL副本。

WSL/容器尚未能运行时，Milvus不能宣称已部署。重启后应先实际验证/v2/vectordb集合、索引、写入和检索，再开启ONCALL_VECTOR_ENABLED。模型真实响应、Milvus和整个应用的验收分别记录，不能互相替代。

## 官方依据

[Ollama Windows](https://docs.ollama.com/windows.md)、[OpenAI兼容](https://docs.ollama.com/api/openai-compatibility.md)、[Embedding模型](https://ollama.com/library/qwen3-embedding:0.6b)、[LLM模型](https://ollama.com/library/qwen3:1.7b)、[Milvus2.6.14](https://github.com/milvus-io/milvus/releases/tag/v2.6.14)、[Docker Windows前置](https://docs.docker.com/desktop/setup/install/windows-install/)。版本和摘要已按官方发行API实查，不将最新版与项目兼容基线混用。

## 本机已执行结果（2026-10-30）

Ollama0.40.13已在本机运行；qwen3-embedding:0.6b（约639MB）与qwen3:1.7b（约1.36GB）已从官方仓库下载完成并校验。真实中文Embedding1024维响应通过；LLM在512输出预算下返回有效中文，未输出或保存reasoning字段。本次测试Embedding约1596ms、LLM约8013ms，含加载和本机条件，仅是功能样本。报告位于docs/verification/local-model-runtime.json。当前AMD驱动不支持所需GPU推理能力，实际日志为CPU；未修改驱动或BIOS。

Docker Desktop已从官方包安装且签名有效，CLI29.9.2、Compose5.6.1；WSL3.0.3和系统组件已安装，Linux子系统启用返回RestartNeeded=true。尚未重启，因此没有运行或验收Milvus。官方v2.6.14Standalone配置和卷路径/本机端口隔离均已准备。请先保存工作并手动重启，再打开Docker Desktop完成首次许可确认和Linux引擎启动，随后执行milvus-local.ps1 -Action start。

.env当前Embedding=LOCAL，LLM=LOCAL；LLM适配器已启用但没有公开聊天入口/Agent任务，不会自行调用模型。ONCALL_VECTOR_ENABLED仍false，待Milvus真实健康后再开启。外部配置独立保留且无真实密钥；选择EXTERNAL必须手工填入对应provider配置，不自动回退。企业微信继续关闭。

## 2026-10-30 重启后复查

本地 Ollama 已重新启动，真实 Embedding 响应为 1024 维（本次约 1151ms），LLM 返回有效中文回答（本次约 7926ms）。未调用外部 API。

Docker Desktop 启动日志报告 `HCS_E_HYPERV_NOT_INSTALLED`。管理员检查确认 BIOS 虚拟化和 SLAT 可用，VirtualMachinePlatform / WSL 均 Enabled，hypervisorlaunchtype 为 Auto，但 HypervisorPresent=false。系统为 Windows 11 家庭版。已补充启用此前 Disabled 的 HypervisorPlatform，系统返回 RestartNeeded=true；尚未自动重启。相关原始诊断保存在忽略目录 `.local/model-deployment/post-reboot-*.json` 与 `hypervisor-repair.json`。

请保存工作后再次手动重启，打开 Docker Desktop，再检查 Linux 引擎。该组件启用后能否解决故障仍需重启后实测；Milvus 尚未启动，也尚未完成真实索引/检索验收，向量功能继续关闭，企业微信继续关闭。续接脚本现直接核验 Docker Linux 引擎，检查限时 20 秒，不再把 wsl --status 返回成功当作 Docker 可用。
## 2026-10-30 第二次重启后的部署调整

管理员实测 HypervisorPresent=true，Docker Linux 引擎已可用，本地 Ollama 已恢复；原虚拟化启动阻碍解除。Milvus v2.6.14 官方发布附件中固定的 `minio/minio:RELEASE.2024-12-18T13-15-44Z` 拉取失败，官方 Quay 同标签也不可用。

新增 `scripts/prepare-minio-local.ps1`：从 MinIO 官方 GitHub 同版本 release 获取 linux-amd64 二进制与官方 SHA256 文件，校验后使用已下载 Milvus 镜像的不可变 digest 作为基础，复制二进制生成 `oncall-minio:20241218-official-binary`，复用已有系统库和 curl。构建禁用网络，构建上下文仅允许该二进制和 Dockerfile；镜像清空入口，继续使用官方 Compose 的 `minio server ...` 命令。固定二进制 SHA256 为 `88182336ab5793488f2caad54846056b330f0dcb5c488b60d52434beeebae3ca`。没有引入第三方镜像仓库。启动脚本将自动完成该步骤。

新增 `scripts/vector-real-smoke.mjs`，用于真实 MySQL + 本地 Ollama 1024 维 + Milvus 集成验收；使用随机独立文档、集合和临时应用端口，验收结束清理，仅成功且清理完成后记录结果。该验证不代表模型检索质量评测，也不调用外部 API 或企业微信。当前验收结果以 `docs/verification/vector-real-smoke.json` 是否存在且为本次成功记录为准。
## 2026-10-31 本地 Milvus 真实验收完成

第二次重启后 HypervisorPresent=true，Docker Linux 引擎已就绪。Milvus v2.6.14、etcd v3.5.25、官方同版本 MinIO 二进制构建的本地镜像均 healthy；Milvus healthz 返回 OK。官方 OCI 镜像层已按官方摘要核验。本机 Ollama 两模型再次实测通过，Embedding 1024维、LLM 中文回答正常。

`node scripts/vector-real-smoke.mjs` 已执行通过真实 MySQL + Ollama + Milvus 的发布/异步索引 READY、Dense/Hybrid-RRF、草稿排除、operator作用域、会话归属与引用复核、原始行号及删除补偿。独立测试文档、集合与临时应用进程均已清理；证据见 [真实向量验收](verification/vector-real-smoke.json)。未使用固定测试向量，也未调用外部 API 或企业微信。本次仅验证服务与工程链路，不评价模型检索质量。

本机 `.env` 已启用 ONCALL_VECTOR_ENABLED=true，Embedding/LLM 保持 LOCAL，企业微信 false。已有文档需要在工作台创建对应向量索引，READY后才参与向量检索。应用读取配置需要重新启动；本次验收应用使用独立18089端口并已停止，未遗留后台测试应用。Milvus/Ollama服务保留运行。

此前“待重启/未部署”的段落为历史检查记录，当前状态以本节和本次真实验收报告为准。依赖部署脚本已完成PowerShell语法检查，Compose config通过，新验收脚本Node22语法检查通过；生产Java代码本轮未改动。
启动维护复核：已修复每次启动强制拉取的问题；存在本地 Milvus 镜像时直接复用，本地 MinIO 镜像会先通过无网络、只读临时容器校验其二进制官方固定 SHA256，通过后无需访问 GitHub。Docker CLI 不在 PATH 时两个脚本均回退到安装路径。已移除当前子进程 PATH 的 Docker 项并阻断 PowerShell 外部 API 请求，真实重复启动验证通过；未中断已有三个服务。