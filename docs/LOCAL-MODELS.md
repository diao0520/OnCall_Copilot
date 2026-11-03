# 本机 Ollama 模型运行时

本项目通过官方 Ollama Windows 便携包运行模型，文件和模型均位于项目 .local/model-deployment，不改全局 PATH、用户模型目录或系统服务。脚本要求 PowerShell 7.4 以上；当前电脑优先 PowerShell 7。

## 初始候选

- Embedding：qwen3-embedding:0.6b，官方目录约639MB，支持中文与多语言。
- 本地 LLM：qwen3:1.7b，官方目录约1.4GB量化模型。

本机20GB内存、Ryzen7和AMD核显，无CUDA。脚本限制并行1、同时加载1个模型、上下文2048，关闭实验性Vulkan入口，按CPU可运行的内存预算部署；实际使用的CPU/GPU后端需根据服务日志与/api/ps实测，不承诺生成速度或生产吞吐。

## 安装与下载

~~~powershell
./scripts/setup-local-models.ps1
# 若仅准备运行时而稍后拉模型
./scripts/setup-local-models.ps1 -SkipPull
~~~

脚本读取 .local/model-deployment/ollama-release.json 中经核对的官方发布信息。当前元数据为v0.40.13的ollama-windows-amd64.zip，约1.6GB，使用官方SHA256检查；模型另需约2GB及运行时解压空间。初次无元数据时，脚本从[固定版本官方发布API](https://api.github.com/repos/ollama/ollama/releases/tags/v0.40.13)读取并验证tag/name/url/size/digest，不自动追随latest；不能从不明站点下载替换包。

只有完整校验/解压后才写 .oncall-install-complete.json。已有未完成目录会停止，避免覆盖未知文件；下载中断保留ZIP供断点续传，拉取模型中断由Ollama复用已下载层。安装过程不修改应用 .env，不自动启用外部 API，也不发送企业微信。

## 进程管理

~~~powershell
./scripts/ollama-local.ps1 -Action start
./scripts/ollama-local.ps1 -Action status
./scripts/ollama-local.ps1 -Action stop
~~~

服务仅监听127.0.0.1:11434，后台窗口隐藏，模型目录在.local/model-deployment/models。PID、完整可执行文件路径和创建时间共同验证进程归属；11434已有非本项目服务时不覆盖、不终止。环境变量只传给新进程，不修改父会话或全局配置。停止会先尝试卸载本项目服务已加载模型，再次核对PID身份后停止服务，模型文件保留。

标准输出和错误日志位于 .local/model-deployment/ollama.out.log、ollama.err.log。脚本不包含模型/API密钥，也不写管理员密码。

## 真实验收

拉取完成不等于应用已连通。需分别检查：

- GET /api/version 返回真实运行时版本。
- GET /api/tags 包含上述两个模型及实际digest。
- POST /v1/embeddings 使用实际向量模型，核对维度、有限值和非零范数；将实际维度写入应用对应LOCAL配置，不能猜测。
- POST /v1/chat/completions 使用本地LLM，确认真实文本响应和耗时。
- 应用采用LOCAL配置后再执行真实Milvus索引/检索验收。

Ollama兼容[OpenAI API](https://docs.ollama.com/api/openai-compatibility.md)，但本地和外部provider必须显式选择，不在本地失败时自动将文档发往云端。真实模型响应、Milvus连通及速度以主代理的最终验证记录为准；本文不预先宣称部署完成。

官方依据：[Windows运行说明](https://docs.ollama.com/windows.md)、[拉取模型API](https://docs.ollama.com/api/pull.md)、[Embedding模型](https://ollama.com/library/qwen3-embedding:0.6b)、[LLM模型](https://ollama.com/library/qwen3:1.7b)。
