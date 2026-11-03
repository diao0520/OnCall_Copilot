# LLM本地/外部提供方切换

本模块为后续诊断Agent准备OpenAI兼容的纯文本聊天适配器，不提供公开Chat接口，不调用工具，不执行模型输出命令。默认oncall.llm.enabled=false。仅配置人员选择的一个提供方生效，连接失败不会自动从本地转外部，避免隐式外发资料和费用。

## 配置

配置前缀oncall.llm：

| 配置项 | 默认/范围 |
|---|---|
| enabled | false，显式启用后才允许请求 |
| provider | LOCAL或EXTERNAL，默认LOCAL |
| local-endpoint | http://127.0.0.1:11434/v1/chat/completions |
| local-model / local-api-key | 本地模型标签/可选凭据 |
| external-endpoint | 外部OpenAI兼容完整chat/completions路径 |
| external-model / external-api-key | 外部模型与凭据，只有EXTERNAL时使用 |
| timeout-seconds | 60，允许5～120，包含响应体读取 |
| max-output-tokens | 512，允许64～4096 |

主应用需将这些配置映射到独立环境变量。切换LLM不会更改Embedding模型或Milvus集合；Embedding/LLM应独立选择提供方。启动时只校验当前选定提供方，不要求未使用的外部配置存在。

LOCAL只允许loopback主机的HTTP/HTTPS；EXTERNAL必须HTTPS。拒绝userinfo、查询参数凭据、fragment及非chat/completions路径，不接受用户请求或文档正文指定URL。配置toString隐藏两个密钥及端点；错误不回显提供方原文、URI或输入。

## 调用契约

ChatClient.complete(List<Message>)接受system/user/assistant角色，最多20条消息、正文总长度20000字符。发送model/messages/max_tokens/temperature=0/stream=false，不发送tools或function。返回Completion(content,model,provider,usage)。usage可空；有值时prompt_tokens/completion_tokens必须非负整数。

只接受一条choices的非空文本message.content。模型返回tool_calls/function_call（包括相应finish_reason）时拒绝，而不是执行或转换成系统命令。HTTP重定向不跟随，请求和响应最多1MB，连接超时3秒、总体请求时限按配置。外部错误以固定503错误码表示；输入越界返回固定400。

本地模型首次加载可能耗时，LLM默认时限60秒不同于Embedding短请求。模型不在适配器内自动下载或安装；部署由本机服务脚本负责。

## 验证

LlmClientTest包含本地真实JDK HTTP测试：LOCAL请求/模型/认证及固定参数，disabled不联网，EXTERNAL配置选择、HTTPS限制、无云端回退、输入边界、文本响应结构、拒绝工具、跳转/大小/完整响应体超时、错误与配置脱敏。测试只使用本地HttpServer，不调用外部API。

本子任务未运行Maven，以避免与主代理构建竞争；实际测试结果应由主代理统一回归后填入。不能把本地fixture的固定回答当成真实本地模型或外部API连通证明。
