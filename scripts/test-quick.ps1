#Requires -Version 7.4
<#
.SYNOPSIS
  低噪声测试入口：完整日志落盘，控制台只回显汇总与失败用例。

.DESCRIPTION
  每次运行生成独立目录 .local/test-quick/<时间戳>/，内含 maven.log / vitest.log /
  playwright.log 与 summary.txt。控制台只打印统计行、失败用例名和日志路径，
  避免把上千行构建输出灌进对话上下文。

.PARAMETER Suite
  backend(默认) | web | e2e | all

.PARAMETER Test
  只跑指定后端测试类，如 -Test DiagnosisReportParserTest,MarkdownChunkerTest。

.PARAMETER WebTest
  只跑指定前端测试文件，如 -WebTest src/diagnosis.test.ts。

.PARAMETER Changed
  根据 git 改动推断受影响的测试类；一个都没命中时退回全量，并明确提示。

.PARAMETER Tail
  失败时回显日志末尾行数，默认 40。

.PARAMETER Plan
  只打印将要执行的 mvn 命令与日志目录，不真正跑测试。

.PARAMETER Detail
  quiet(默认) 只回显统计行与失败用例；verbose 额外回显失败用例数、maven 关键行与日志末尾。

.PARAMETER KeepLast
  保留最近多少次运行日志，默认 20；更早的自动清理，0 表示不清理。

.PARAMETER OutDir
  自定义日志目录；默认 .local/test-quick/<时间戳>。

.EXAMPLE
  ./scripts/test-quick.ps1
  ./scripts/test-quick.ps1 -Suite all -Changed
  ./scripts/test-quick.ps1 -Test DiagnosisFlowTest -Tail 60

.NOTES
  构建目录固定为 .build-quick（已被 .gitignore 的 **/.build-*/ 覆盖），
  与正在运行的后端 target 包隔离，可在后端运行时安全执行回归。
#>
param(
    [ValidateSet('backend', 'web', 'e2e', 'all')] [string]$Suite = 'backend',
    [string[]]$Test = @(),
    [string[]]$WebTest = @(),
    [switch]$Changed,
    [switch]$Plan,
    [ValidateSet('quiet', 'verbose')] [string]$Detail = 'quiet',
    [int]$KeepLast = 20,
    [int]$Tail = 40,
    [string]$OutDir = ''
)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$web = Join-Path $root 'oncall-web'
$buildDir = '.build-quick'
$Script:RunStart = Get-Date
$stamp = Get-Date -Format 'yyyyMMdd-HHmmss'
if ([string]::IsNullOrWhiteSpace($OutDir)) { $OutDir = Join-Path $root ".local/test-quick/$stamp" }
New-Item -ItemType Directory -Path $OutDir -Force | Out-Null
$lines = [System.Collections.Generic.List[string]]::new()
function Say([string]$Text) { $lines.Add($Text); Write-Output $Text }

# 保留最近 N 轮日志，避免 .local/test-quick 无限增长。只删本脚本自己建的目录。
function Clear-OldRuns([string]$Parent, [int]$Keep) {
    if ($Keep -le 0) { return }
    $runs = @(Get-ChildItem -LiteralPath $Parent -Directory -ErrorAction SilentlyContinue |
            Where-Object { $_.Name -match '^\d{8}-\d{6}$' } |
            Sort-Object Name -Descending)
    foreach ($old in ($runs | Select-Object -Skip $Keep)) {
        Remove-Item -LiteralPath $old.FullName -Recurse -Force -ErrorAction SilentlyContinue
    }
}

# 原生命令统一走管道落盘：stdout/stderr 合并，保留 $LASTEXITCODE，中文不乱码。
function Invoke-Logged {
    param([string]$Name, [string]$Exe, [string[]]$ArgList, [string]$WorkDir)
    $log = Join-Path $OutDir "$Name.log"
    Push-Location -LiteralPath $WorkDir
    try {
        & $Exe @ArgList 2>&1 | Out-File -LiteralPath $log -Encoding utf8
        $code = $LASTEXITCODE
    } finally { Pop-Location }
    [pscustomobject]@{ Name = $Name; ExitCode = $code; Log = $log }
}

# 只取聚合数字与失败用例，永不整读 surefire 文本报告。
function Read-Surefire([string]$Dir) {
    $files = @(Get-ChildItem -LiteralPath $Dir -Filter '*.xml' -ErrorAction SilentlyContinue | Where-Object { $_.LastWriteTime -ge $Script:RunStart })
    if ($files.Count -eq 0) { return $null }
    $bad = [System.Collections.Generic.List[object]]::new()
    $tests = 0; $failures = 0; $errors = 0; $skipped = 0; $time = 0.0
    foreach ($f in $files) {
        try { $suite = ([xml](Get-Content -LiteralPath $f.FullName -Raw)).testsuite } catch { continue }
        if ($null -eq $suite) { continue }
        $tests += [int]$suite.tests; $failures += [int]$suite.failures
        $errors += [int]$suite.errors; $skipped += [int]$suite.skipped
        $time += [double]$suite.time
        foreach ($tc in $suite.testcase) {
            if ($null -eq $tc) { continue }
            foreach ($kind in 'failure', 'error') {
                $node = $tc.SelectSingleNode($kind)
                if ($null -eq $node) { continue }
                $msg = ([string]$node.GetAttribute('message')).Split("`n")[0].Trim()
                if ($msg.Length -gt 160) { $msg = $msg.Substring(0, 160) + '…' }
                $bad.Add([pscustomobject]@{ Kind = $kind; Case = "$($tc.classname)#$($tc.name)"; Message = $msg })
            }
        }
    }
    [pscustomobject]@{
        Suites = $files.Count; Tests = $tests; Failures = $failures; Errors = $errors
        Skipped = $skipped; Seconds = [math]::Round($time, 1); Bad = $bad
    }
}

function Show-Tail([string]$Log, [int]$Count) {
    if (-not (Test-Path -LiteralPath $Log)) { return }
    $all = @(Get-Content -LiteralPath $Log -Encoding utf8 -ErrorAction SilentlyContinue)
    if ($all.Count -eq 0) { return }
    Say "  --- 日志末尾 $Count 行 ---"
    foreach ($l in ($all | Select-Object -Last $Count)) { Say "  $l" }
}

# 跳过 Maven 通用的 HELP/URL 噪声，先摘出真正的测试失败行与汇总行。
function Show-MavenSignal([string]$Log, [int]$FallbackTail) {
    if (-not (Test-Path -LiteralPath $Log)) { return }
    $all = @(Get-Content -LiteralPath $Log -Encoding utf8 -ErrorAction SilentlyContinue)
    if ($all.Count -eq 0) { return }
    $pattern = '^\s*\[ERROR\]\s+(Tests run:|Failures:|Errors:)|^\s*\[ERROR\]\s+Failed to execute goal|COMPILATION ERROR|^\s*\[ERROR\].*cannot find symbol|BUILD FAILURE|^\s*\[ERROR\].*\.java:\[\d+|^\s*at io\.oncall\.[\w.]+\([\w.]+\.java:\d+\)'
    $signal = @($all | Where-Object { $_ -match $pattern } | Select-Object -First 20)
    if ($signal.Count -gt 0) {
        Say "  --- maven 关键行 ($($signal.Count)) ---"
        foreach ($l in $signal) { Say "  $($l.Trim())" }
    } else {
        Say "  --- 日志末尾 $FallbackTail 行 ---"
        foreach ($l in ($all | Select-Object -Last $FallbackTail)) { Say "  $($l.TrimEnd())" }
    }
}

# 改动文件名 -> 命中的测试类；Requires -Changed。
function Get-ChangedTestClasses {
    Push-Location -LiteralPath $root
    try { $status = @(& git status --porcelain 2>$null) } finally { Pop-Location }
    $names = foreach ($line in $status) {
        if ($line.Length -le 3) { continue }
        $path = $line.Substring(3).Trim()
        if ($path -match '->') { $path = ($path -split '->')[-1].Trim() }
        # 只取真正被修改/新增的 Java 源码；文档、配置和 .local 产物不参与推断。
        if ($path -notmatch '\.java$') { continue }
        if ($path -notmatch '^(alert-service|oncall-common)/src/main/java/.+\.java$') { continue }
        $base = [IO.Path]::GetFileNameWithoutExtension($path)
        if ($base) { $base }
    }
    $names = @($names | Sort-Object -Unique)
    if ($names.Count -eq 0) { return @() }
    $testRoot = Join-Path $root 'alert-service/src/test/java'
    $hit = foreach ($tf in (Get-ChildItem -LiteralPath $testRoot -Recurse -File -Filter '*Test.java')) {
        $content = Get-Content -LiteralPath $tf.FullName -Raw -ErrorAction SilentlyContinue
        foreach ($n in $names) {
            if ($content -match "\b$([regex]::Escape($n))\b") { $tf.BaseName; break }
        }
    }
    @($hit | Sort-Object -Unique)
}

Say "[test-quick] suite=$Suite  run=$stamp"
Say "  logs: $OutDir"
$exit = 0

$runBackend = $Suite -in 'backend', 'all'
$runWeb = $Suite -in 'web', 'all'
$runE2e = $Suite -in 'e2e', 'all'

if ($runBackend) {
    $selected = @($Test)
    if ($Changed -and $selected.Count -eq 0) {
        $selected = @(Get-ChangedTestClasses)
        if ($selected.Count -eq 0) {
            Say "  [changed] 未从 git 改动推断出测试类，退回全量后端回归"
        } else {
            Say "  [changed] 命中 $($selected.Count) 个测试类"
        }
    }
    $mvnArgs = @('-B', "-Doncall.build.directory=$buildDir", '-pl', 'alert-service', '-am', 'test')
    if ($selected.Count -gt 0) {
        $mvnArgs += "-Dtest=$($selected -join ',')"
        $mvnArgs += '-Dsurefire.failIfNoSpecifiedTests=false'
        Say "  [backend] 定向: $($selected -join ', ')"
    } else {
        Say "  [backend] 全量"
    }
    if ($Plan) {
        Say "  [plan] mvn $($mvnArgs -join ' ')"
        Say "  [plan] 只打印计划，未执行"
    } else {
        $sw = [Diagnostics.Stopwatch]::StartNew()
        $r = Invoke-Logged -Name 'backend' -Exe 'mvn' -ArgList $mvnArgs -WorkDir $root
        $sw.Stop()
        $stats = Read-Surefire (Join-Path $root "alert-service/$buildDir/surefire-reports")
        Say "  maven exit=$($r.ExitCode)  wall=$([math]::Round($sw.Elapsed.TotalSeconds,1))s"
        if ($null -eq $stats) {
            Say "  [backend] 未生成 surefire 报告（多半是编译失败），查看日志定位"
            Show-Tail $r.Log $Tail
            $exit = 1
        } else {
            Say "  tests=$($stats.Tests) pass=$($stats.Tests - $stats.Failures - $stats.Errors - $stats.Skipped) fail=$($stats.Failures) error=$($stats.Errors) skip=$($stats.Skipped) suites=$($stats.Suites) time=$($stats.Seconds)s"
            if ($stats.Bad.Count -gt 0) {
                # 同一根因会让几十个用例同时报错，逐条打印等于把日志搬进对话。
                # 先按 message 归并，只展开出现次数最多的几个根因。
                $groups = @($stats.Bad | Group-Object Message | Sort-Object Count -Descending)
                Say "  --- 失败用例 $($stats.Bad.Count) 条，归并为 $($groups.Count) 类根因 ---"
                foreach ($g in $groups) {
                    $sample = ($g.Group | Select-Object -First 2 | ForEach-Object { $_.Case }) -join ', '
                    $more = if ($g.Count -gt 2) { " …(+$($g.Count - 2))" } else { '' }
                    Say "  x [$($g.Count)x] $($g.Name)"
                    Say "      $sample$more"
                }
                if ($Detail -eq 'verbose') { Show-MavenSignal $r.Log $Tail }
                # Mockito 内联 mock 依赖 JVM self-attach（fork 外部 java 进程），沙箱下必失败。
                # 这不是代码缺陷，误判会浪费大量时间，所以单独点出来。
                if ($stats.Bad.Message -match 'MockMaker|self-attach|Byte Buddy') {
                    Say "  env: 检测到 Mockito self-attach 失败 —— 当前执行环境禁止 fork 外部进程，"
                    Say "       需在完整权限下重跑（DSH 里用 danger-full-access），与代码无关。"
                }
                Say "  hint: 需要堆栈时加 -Detail verbose，或直接看 $($r.Log)"
                $exit = 1
            } elseif ($r.ExitCode -ne 0) {
                # 测试全绿但构建失败：编译错误、覆盖率门禁等。
                Say "  [backend] 测试通过但构建失败，查看 maven 关键行"
                Show-MavenSignal $r.Log $Tail
                $exit = 1
            }
        }
    }
}

if ($runWeb) {
    $webArgs = @('run', 'test', '--', '--reporter=dot')
    if ($WebTest.Count -gt 0) { $webArgs += $WebTest; Say "  [web] 定向: $($WebTest -join ' ')" } else { Say "  [web] 全量" }
    if ($Plan) {
        Say "  [plan] npm $($webArgs -join ' ')  (cwd oncall-web)"
    } else {
        $r = Invoke-Logged -Name 'web' -Exe 'npm' -ArgList $webArgs -WorkDir $web
        $logText = [string](Get-Content -LiteralPath $r.Log -Raw -Encoding utf8 -ErrorAction SilentlyContinue)
        Say "  vitest exit=$($r.ExitCode)"
        # vitest 汇总固定为 'Test Files ...' 与 'Tests ...' 两行，整行抓取比精确计数更稳。
        $summary = [regex]::Matches($logText, '(?m)^\s*(Test Files|Tests|Errors)\s{2,}(.+)$')
        if ($summary.Count -gt 0) {
            foreach ($s in $summary) { Say "  $($s.Groups[1].Value.Trim()) $($s.Groups[2].Value.Trim())" }
        }
        if ($r.ExitCode -ne 0) {
            Say "  --- 失败详情 ---"
            $interesting = @(Get-Content -LiteralPath $r.Log -Encoding utf8 -ErrorAction SilentlyContinue |
                    Where-Object { $_ -match 'FAIL |× |AssertionError|Error:|Startup Error|spawn EPERM' } |
                    Select-Object -First 20)
            foreach ($l in $interesting) { Say "  $($l.TrimEnd())" }
            $exit = 1
        }
    }
}

if ($runE2e) {
    if ($Plan) {
        Say "  [plan] npm run e2e -- --reporter=dot  (cwd oncall-web)"
    } else {
        $r = Invoke-Logged -Name 'e2e' -Exe 'npm' -ArgList @('run', 'e2e', '--', '--reporter=dot') -WorkDir $web
        $logText = [string](Get-Content -LiteralPath $r.Log -Raw -Encoding utf8 -ErrorAction SilentlyContinue)
        Say "  playwright exit=$($r.ExitCode)"
        $pSummary = [regex]::Match($logText, '(?m)^\s*(\d+)\s+(passed|failed|flaky|skipped)\b.*$')
        if ($pSummary.Success) { Say "  $($pSummary.Value.Trim())" }
        if ($r.ExitCode -ne 0) {
            Say "  --- 失败详情 ---"
            $interesting = @(Get-Content -LiteralPath $r.Log -Encoding utf8 -ErrorAction SilentlyContinue |
                    Where-Object { $_ -match '✘|✗|Error:|Timeout|expect\(' } |
                    Select-Object -First 20)
            foreach ($l in $interesting) { Say "  $($l.TrimEnd())" }
            $exit = 1
        }
    }
}

Say "  ---- $(if ($exit -eq 0) { 'PASS' } else { 'FAIL' }) ----"
Say "  detail: $OutDir"
$lines | Set-Content -LiteralPath (Join-Path $OutDir 'summary.txt') -Encoding utf8
Clear-OldRuns -Parent (Split-Path -Parent $OutDir) -Keep $KeepLast
exit $exit
