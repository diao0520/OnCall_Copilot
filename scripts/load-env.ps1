param([string]$Path = (Join-Path (Split-Path -Parent $PSScriptRoot) '.local\.env'))
$ErrorActionPreference = 'Stop'
if (-not (Test-Path -LiteralPath $Path -PathType Leaf)) { return }
$entries = @{}
foreach ($line in Get-Content -LiteralPath $Path -Encoding UTF8) {
    if ([string]::IsNullOrWhiteSpace($line) -or $line.TrimStart().StartsWith('#')) { continue }
    if ($line -notmatch '^\s*(ONCALL_[A-Z0-9_]+)\s*=(.*)$') { throw '.local/.env包含不支持的配置行；仅允许ONCALL_变量，文件不会作为代码执行' }
    $name = $Matches[1]
    $value = $Matches[2].Trim()
    if ($entries.ContainsKey($name)) { throw ".local/.env存在重复变量: $name" }
    if ($value.Length -ge 2 -and (($value.StartsWith('"') -and $value.EndsWith('"')) -or ($value.StartsWith("'") -and $value.EndsWith("'")))) { $value = $value.Substring(1, $value.Length - 2) }
    $entries[$name] = $value
}
foreach ($name in $entries.Keys) {
    if (-not (Test-Path -LiteralPath "Env:$name")) { [Environment]::SetEnvironmentVariable($name, $entries[$name], 'Process') }
}
