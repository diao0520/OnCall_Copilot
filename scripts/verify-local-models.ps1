#Requires -Version 7.4
param([string]$EmbeddingModel='qwen3-embedding:0.6b',[string]$ChatModel='qwen3:1.7b')
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$reportPath=Join-Path $root 'docs/verification/local-model-runtime.json'
$base='http://127.0.0.1:11434'
$version=Invoke-RestMethod "$base/api/version" -TimeoutSec 5
$tags=Invoke-RestMethod "$base/api/tags" -TimeoutSec 5
foreach($name in @($EmbeddingModel,$ChatModel)){if(-not($tags.models|Where-Object name -EQ $name)){throw "本地模型尚未就绪：$name"}}
$timer=[Diagnostics.Stopwatch]::StartNew()
$input=@{model=$EmbeddingModel;input=@('数据库连接池耗尽，检查慢事务与活跃连接。');encoding_format='float'}|ConvertTo-Json -Compress
$embedding=Invoke-RestMethod "$base/v1/embeddings" -Method Post -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($input)) -TimeoutSec 180
$timer.Stop()
$vector=@($embedding.data[0].embedding)
if($vector.Count-ne1024){throw "Embedding维度与选定配置不一致：$($vector.Count)"}
$embeddingMs=$timer.ElapsedMilliseconds
$timer.Restart()
$prompt=@{model=$ChatModel;messages=@(@{role='user';content='请只回复一句中文：本地模型连接成功。 /no_think'});stream=$false;temperature=0;max_tokens=512}|ConvertTo-Json -Depth 5 -Compress
$chat=Invoke-RestMethod "$base/v1/chat/completions" -Method Post -ContentType 'application/json; charset=utf-8' -Body ([Text.Encoding]::UTF8.GetBytes($prompt)) -TimeoutSec 240
$timer.Stop()
$answer=$chat.choices[0].message.content
if([string]::IsNullOrWhiteSpace($answer)){throw '本地LLM没有返回有效回答，未标记通过'}
$report=@{kind='REAL_LOCAL_MODELS';runtime='ollama';runtimeVersion=$version.version;embeddingModel=$EmbeddingModel;dimension=$vector.Count;embeddingLatencyMs=$embeddingMs;chatModel=$ChatModel;chatResponseReceived=$true;chatLatencyMs=$timer.ElapsedMilliseconds;cloudCalled=$false;milvusValidated=$false;validatedAt=[DateTime]::UtcNow.ToString('o')}
$report|ConvertTo-Json|Set-Content -LiteralPath $reportPath -Encoding utf8
Write-Output "本地Embedding真实响应通过，维度$($vector.Count)，本次耗时$embeddingMs ms。"
Write-Output "本地LLM真实响应通过，本次耗时$($timer.ElapsedMilliseconds) ms；未调用外部API。"
Write-Output "测试回答：$answer"
