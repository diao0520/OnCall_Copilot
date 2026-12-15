#Requires -Version 7.4
param([ValidateSet('LOCAL','EXTERNAL')] [string]$Embedding='LOCAL',[ValidateSet('LOCAL','EXTERNAL')] [string]$Llm='LOCAL')
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
$envPath=Join-Path $projectRoot '.local/.env'
if(-not(Test-Path -LiteralPath $envPath)){throw '请先创建项目.local/.env'}
$values=@{}
foreach($line in Get-Content -LiteralPath $envPath -Encoding utf8){if($line-match '^(ONCALL_[A-Z0-9_]+)=(.*)$'){$values[$Matches[1]]=$Matches[2]}}
if($Embedding-eq'EXTERNAL'){foreach($key in @('ONCALL_EXTERNAL_EMBEDDING_ENDPOINT','ONCALL_EXTERNAL_EMBEDDING_MODEL','ONCALL_EXTERNAL_EMBEDDING_DIMENSION','ONCALL_EXTERNAL_EMBEDDING_REVISION','ONCALL_EXTERNAL_EMBEDDING_COLLECTION')){if(-not$values[$key]){throw "外部Embedding尚未配置：$key"}}}
if($Llm-eq'EXTERNAL'){foreach($key in @('ONCALL_EXTERNAL_LLM_ENDPOINT','ONCALL_EXTERNAL_LLM_MODEL')){if(-not$values[$key]){throw "外部LLM尚未配置：$key"}}}
# Preserve keys and credentials; only the explicit provider selections change.
$text=Get-Content -Raw -LiteralPath $envPath
foreach($entry in @{ONCALL_EMBEDDING_PROVIDER=$Embedding;ONCALL_LLM_PROVIDER=$Llm}.GetEnumerator()){
 $pattern='(?m)^'+[regex]::Escape($entry.Key)+'=.*$'
 if($text-match$pattern){$text=[regex]::Replace($text,$pattern,$entry.Key+'='+$entry.Value)}else{$text+="
$($entry.Key)=$($entry.Value)"}
}
[IO.File]::WriteAllText($envPath,$text.TrimEnd()+"
")
Write-Output "Embedding提供方已设为$Embedding，LLM提供方已设为$Llm；重启应用后生效，不自动调用外部API。"
