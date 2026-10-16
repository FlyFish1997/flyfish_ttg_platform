<#
  一键启动后端（开发用）。

  用法：
    .\start.ps1                    # 起后端，控制台/库都用开发默认值
    .\start.ps1 -WithFrontend      # 同时在后台起前端（一条命令就能用界面）
    .\start.ps1 -Demo              # 额外造一套演示数据（店家 demo_shop / 玩家 demo_player，密码 Demo12345）
    .\start.ps1 -Reset             # 先删掉开发库再起（改过表结构后必须这么做）
    .\start.ps1 -Demo -Reset -WithFrontend
    .\start.ps1 -Demo -Port 9090

  不加 -WithFrontend 时只起后端（行为与以前完全一致）；
  加 -WithFrontend 时前端用 Start-Process 在后台起，日志落 .probe/frontend-dev.out.log /
  .probe/frontend-dev.err.log，后端仍在本窗口前台运行。

  它做了什么、以及为什么这么做，见 docs/部署与启动.md。
#>
[CmdletBinding()]
param(
    [switch]$Demo,
    [switch]$Reset,
    [switch]$WithFrontend,
    [int]$Port = 8080
)

$ErrorActionPreference = 'Stop'
$repoRoot = $PSScriptRoot
$backend  = Join-Path $repoRoot 'backend'
$dataDir  = Join-Path $backend 'data'
$settings = Join-Path $repoRoot '.sandbox\settings.xml'

if (-not (Test-Path $settings)) {
    Write-Warning "找不到 $settings —— 没有它 Maven 会去公网仓库。若你的环境本来就能联网，可以忽略。"
    $settings = $null
}

# ---- 1. 生成 schema.sql（表结构的唯一真源是 tools/schema/designs/*.json）----
Write-Host '[1/4] 生成 schema.sql ……' -ForegroundColor Cyan
Push-Location $repoRoot
try {
    node tools/schema/generate.mjs
    if ($LASTEXITCODE -ne 0) { throw "generate.mjs 失败（退出码 $LASTEXITCODE）" }
} finally { Pop-Location }

# ---- 2. 可选：重置开发库 ----
if ($Reset) {
    Write-Host '[2/4] 重置开发库 ……' -ForegroundColor Yellow
    if (Test-Path $dataDir) {
        Remove-Item -Recurse -Force $dataDir
        Write-Host "      已删除 $dataDir"
    } else {
        Write-Host '      本来就不存在，跳过'
    }
} else {
    Write-Host '[2/4] 保留开发库（要重建请加 -Reset）'
    Write-Host '      注意：改过表结构后**必须** -Reset，否则新列不会出现在库里' -ForegroundColor Yellow
}

# ---- 3. 组装启动参数 ----
Write-Host '[3/4] 准备启动参数 ……' -ForegroundColor Cyan
$mvnArgs = @('-B', '-ntp')
if ($settings) { $mvnArgs += @('-s', $settings) }
$mvnArgs += @('-f', 'backend/pom.xml', 'spring-boot:run')

$env:APP_DEMO_ENABLED = if ($Demo) { 'true' } else { 'false' }
if ($Port -ne 8080) { $env:SERVER_PORT = "$Port" }

Write-Host "      demo 数据：$($env:APP_DEMO_ENABLED)"
if ($Demo) { Write-Host '      演示账号：demo_shop / demo_player，密码都是 Demo12345' -ForegroundColor Green }

# ---- 3.5 可选：先把前端在后台起起来（-WithFrontend；后端仍在前台）----
#  契约见 docs/接口契约.md §21.2。前端起不来**不得**连累后端，一律降级为打印补救命令后继续。
if ($WithFrontend) {
    Write-Host '[前端] 在后台启动前端 ……' -ForegroundColor Cyan
    $frontendDir = Join-Path $repoRoot 'frontend'
    $probeDir    = Join-Path $repoRoot '.probe'
    $frontendUrl = 'http://127.0.0.1:5173'

    # D21（契约 §22.2）：Get-NetTCPConnection 属于 NetTCPIP 模块。缺该模块的机器上
    # 「命令不存在」在这里是**终止性**错误（$ErrorActionPreference='Stop'），
    # -ErrorAction SilentlyContinue 抑制不了它。所以先探测可用性，不可用就降级为
    # 「直接尝试起前端」——绝不 throw、绝不连累后端启动。
    $hasPortProbe = $false
    try { $hasPortProbe = [bool](Get-Command Get-NetTCPConnection -ErrorAction SilentlyContinue) } catch { $hasPortProbe = $false }

    if (-not $hasPortProbe) {
        Write-Host '      无法探测端口（缺 NetTCPIP 模块 / Get-NetTCPConnection 不可用），已直接尝试启动前端' -ForegroundColor Yellow
        $listening = $null
    } else {
        $listening = Get-NetTCPConnection -State Listen -LocalPort 5173 -ErrorAction SilentlyContinue
    }
    if ($listening) {
        Write-Host "      5173 已在运行，跳过启动（$frontendUrl）" -ForegroundColor Yellow
    } elseif (-not (Test-Path (Join-Path $frontendDir 'node_modules'))) {
        Write-Host '      frontend/node_modules 不存在，跳过前端（后端照常起）。补救：' -ForegroundColor Yellow
        Write-Host '        cd frontend; pnpm.cmd install' -ForegroundColor Yellow
    } else {
        # 用 pnpm.cmd（本机执行策略全为 Undefined，pnpm.ps1 会报「禁止运行脚本」）
        $pnpmExe = (Get-Command pnpm.cmd -ErrorAction SilentlyContinue).Source
        if (-not $pnpmExe) {
            Write-Host '      PATH 里找不到 pnpm.cmd，跳过前端（后端照常起）。补救：' -ForegroundColor Yellow
            Write-Host '        cd frontend; pnpm.cmd install' -ForegroundColor Yellow
        } else {
            try {
                if (-not (Test-Path $probeDir)) { New-Item -ItemType Directory -Path $probeDir | Out-Null }
                $outLog = Join-Path $probeDir 'frontend-dev.out.log'
                $errLog = Join-Path $probeDir 'frontend-dev.err.log'
                # `-Port 9090` 这类非 8080 后端：Vite 代理默认仍指 8080 → 界面会静默打错后端。
                # 子进程**继承**父进程当前环境，所以在 Start-Process 之前设好即可（批次 13 验证者的发现①）。
                $proxyTarget = "http://127.0.0.1:$Port"
                $env:VITE_PROXY_TARGET = $proxyTarget
                try {
                    $fe = Start-Process -FilePath $pnpmExe -ArgumentList @('run', 'dev') `
                            -WorkingDirectory $frontendDir `
                            -RedirectStandardOutput $outLog -RedirectStandardError $errLog `
                            -WindowStyle Hidden -PassThru
                } finally {
                    Remove-Item Env:\VITE_PROXY_TARGET -ErrorAction SilentlyContinue
                }
                Write-Host "      前端已在后台启动：$frontendUrl（PID $($fe.Id)，首次要几秒才可访问）" -ForegroundColor Green
                Write-Host "      代理目标：$proxyTarget" -ForegroundColor DarkGray
                Write-Host "      日志：$outLog / $errLog" -ForegroundColor DarkGray
            } catch {
                Write-Host "      前端启动失败：$($_.Exception.Message)" -ForegroundColor Yellow
                Write-Host '        （后端照常起；修好后可手动 cd frontend; pnpm.cmd run dev）' -ForegroundColor Yellow
            }
        }
    }
    Write-Host '      后端在**这个窗口**（前台），前端在**后台**：关掉这个窗口只会停后端。' -ForegroundColor DarkGray
}

# ---- 4. 起服务 ----
$url = "http://localhost:$Port"
Write-Host "[4/4] 启动后端 —— 起来后打开 $url 体验" -ForegroundColor Green
if ($WithFrontend) { Write-Host "      界面请开 $frontendUrl（$url 只回 401）" -ForegroundColor Green }
Write-Host '      按 Ctrl+C 停止。' -ForegroundColor DarkGray
Write-Host ''

& mvn @mvnArgs
exit $LASTEXITCODE
