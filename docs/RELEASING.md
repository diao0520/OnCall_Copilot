# 发布与开源清单

本文只回答一件事：**把仓库推上 GitHub 之前，还有哪些事必须由人做**。代码、配置、工作流已经就位，剩下的都是需要账号、凭据、分支保护或商业判断的环节，无法在仓库里预先完成。

更新于 2026-12-14。

---

## 1. 仓库元信息（已完成）

账号与仓库名已固定为 `diao0520/OnCall_Copilot`，原先的 `OWNER/REPO`、`@OWNER` 占位已全部替换，涉及位置：

| 位置 | 字段 |
|---|---|
| `pom.xml` | `url`、`scm.url`、`scm.connection`、`scm.developerConnection` |
| `README.md` | 克隆命令、CI 徽章地址 |
| `CITATION.cff` | `repository-code`、`url` |
| `.github/CODEOWNERS` | `* @diao0520` |
| `.github/ISSUE_TEMPLATE/config.yml` | 安全私报与 Discussions 入口 |
| `.github/FUNDING.yml` | `github: [diao0520]`（注释态，开通 Sponsors 后取消注释） |

换账号或改名时，自检残留占位：

```powershell
git grep -nIE 'OWNER/REPO|@OWNER|\[OWNER\]' -- ':!docs/RELEASING.md'
```

---

## 2. 只能在 GitHub 网页上做的事

仓库本地已经配好，但下面这些是**仓库设置**，无法用文件提交：

1. **分支保护**（Settings → Branches → Add rule，目标 `main`）
   - 勾选 `Require a pull request before merging`，至少 1 个批准
   - 勾选 `Require status checks to pass`，选中 CI 的三个 job：`后端测试`、`前端检查与单元测试`、`端到端测试`
   - 勾选 `Require branches to be up to date before merging`
   - 勾选 `Do not allow bypassing the above settings`（连管理员也受约束）
2. **Secret scanning / Push protection**（Settings → Code security）
   - 开启 `Dependabot alerts` 与 `Dependabot security updates`，`dependabot.yml` 只管版本更新，不管漏洞告警
   - 开启 `Secret scanning` 与 `Push protection`，公开仓库免费
   - 开 `Code scanning` 的 `Default` 之外的 `Advanced` 不需要手动建：`.github/workflows/codeql.yml` 已就位，首次 push 后 Security → Code scanning 会自动出现结果。若仓库启用了 Default setup，先在 Settings → Code security → Code scanning 里切到 `Advanced`，否则会与工作流重复上传 SARIF 而报错
3. **Private vulnerability reporting**（Settings → Code security）
   - 开启后 `SECURITY.md` 里的 "Report a vulnerability" 链接才可用
4. **Discussions**（Settings → Features）
   - `ISSUE_TEMPLATE/config.yml` 已把问答引导到 Discussions，不开启会 404
5. **Actions 权限**（Settings → Actions → General）
   - `Workflow permissions` 选 `Read and write permissions`，否则 `release.yml` 无法创建 Release
   - 勾选 `Allow GitHub Actions to create and approve pull requests`（Dependabot 自动 PR 需要）
6. **仓库描述与话题**（右上角 About）
   - 描述建议：`面向 Java 微服务的运维告警助手：告警聚合、AI 诊断证据链、知识沉淀`
   - Topics：`incident-response`、`observability`、`aiops`、`on-call`、`spring-boot`、`vue3`、`llm`

---

## 3. 首次发布流程

```powershell
# 1) 确认本地全绿（与 CI 同一套命令）
.\mvnw.cmd -B -pl alert-service -am spotless:check verify
cd oncall-web; npm ci; npm run typecheck; npm run lint; npm run test; npm run build; cd ..

# 2) 关联远端并推送
git remote add origin git@github.com:diao0520/OnCall_Copilot.git
git push -u origin main

# 3) 打 tag 触发 Release 工作流
git tag -a v0.1.0 -m "v0.1.0"
git push origin v0.1.0
```

`release.yml` 在 tag 推送后做四件事：干净环境复跑 `spotless:check verify`、打包后端 exec jar 与前端 dist、生成 `SHA256SUMS`、以 `CHANGELOG.md` 为发布说明创建 Release。三项里任一失败都不发布。

**版本号口径**：`pom.xml` 与 `oncall-web/package.json` 目前都是 `0.1.0-SNAPSHOT`。正式发布前把两处都改成 `0.1.0`（去掉 `-SNAPSHOT`），并让 tag 与之对应；`CHANGELOG.md` 里把 `[未发布]` 改成 `[0.1.0] - 发布日期`。之后开发再回到 `-SNAPSHOT`。

---

## 4. 已知不随仓库分发的内容

这些文件**故意**不入库，clone 下来没有它们是正常的，不要当缺陷修：

| 内容 | 原因 | 复现方式 |
|---|---|---|
| `OnCall_Copilot_..._PRD_详细版_V2.0.md` | 315 KB 内部需求草稿，结论已并入 README 与 `docs/ROADMAP.md` | 无（内部资料） |
| `docs/verification/**/*-raw.zip` | 容量压测原始归档，单个最大 311 MB | 各 `docs/verification/capacity-*.md` 里记录了完整命令行 |
| `.local/**` | 本机运行产物（日志、压测样本、Prometheus 数据） | 跑起来自然生成 |
| `scripts/capacity-*.mjs`、`scripts/capacity-*.ps1` | 绑定具体机器的端口与进程 | 无（本机工具） |
| `demo-service/` | 演示用假服务 | 无 |
| `.local/.env`、`.local/.env.compose`、`.local/.env.mq-validation` | 含真实密码 | 从 `.env.example`、`.env.compose.example` 复制到 `.local/` 后填写 |

文档里指向这些文件的链接已全部改成行内代码，clone 后不会出现 404。

---

## 5. 维护节奏

| 周期 | 事项 |
|---|---|
| 每周 | 处理 Dependabot 的 Maven / npm / Actions PR；合并前必须 CI 全绿 |
| 每月 | 复核 `SECURITY.md` 的支持范围与加固清单；跑一次 `./mvnw.cmd versions:display-dependency-updates` |
| 每季度 | 复核 `docs/ROADMAP.md` 与 `docs/PRD-COMPLETION-REPORT.md` 的口径日期，过时结论标注历史口径 |
| 每次发布 | 更新 `CHANGELOG.md`、`CITATION.cff` 的 `version` 与 `date-released` |

---

## 6. 开源前自检脚本

仓库里的验证命令覆盖代码，不覆盖"配置是否被改动"。下面这两段可以直接跑，用来确认仓库处于可发布状态：

```powershell
# a) 文档内链是否全部指向被跟踪的文件（clone 后不出现 404）
$tracked = @{}; git ls-files | % { $tracked[$_.Replace('\','/')] = 1 }
$dirs = @{}
foreach ($k in $tracked.Keys) { $p = $k.Split('/'); for ($i=1; $i -lt $p.Count; $i++) { $dirs[($p[0..($i-1)] -join '/')] = 1 } }
$bad = @()
foreach ($f in (git ls-files | ? { $_ -like '*.md' })) {
  $dir = (Split-Path -Parent $f).Replace('\','/')
  foreach ($m in [regex]::Matches((Get-Content $f -Raw), '\]\(([^)#\s<>]+?)(?:#[^)]*)?\)')) {
    $t = $m.Groups[1].Value.Replace('\','/')
    if ($t -match '^(https?:|mailto:|#)' -or $t -eq '') { continue }
    $st = New-Object System.Collections.Generic.List[string]
    $joined = if ([string]::IsNullOrEmpty($dir)) { $t } else { "$dir/$t" }
    foreach ($s in $joined.Split('/')) {
      if ($s -eq '..') { if ($st.Count) { $st.RemoveAt($st.Count-1) } } elseif ($s -and $s -ne '.') { $st.Add($s) }
    }
    $rel = $st -join '/'
    if (-not ($tracked.ContainsKey($rel) -or $dirs.ContainsKey($rel))) { $bad += "$f -> $rel" }
  }
}
"断链 $($bad.Count) 处"; $bad

# b) 是否有疑似机密被提交
git grep -nIE 'BEGIN [A-Z ]*PRIVATE KEY|AKIA[0-9A-Z]{16}|gh[pousr]_[A-Za-z0-9]{36,}|xox[baprs]-[A-Za-z0-9-]{10,}'
```

两段都应当无输出。
