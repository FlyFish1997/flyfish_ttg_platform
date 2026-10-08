<#
  一键启动后端（开发用）。

  用法：
    .\start.ps1              # 起后端，控制台/库都用开发默认值
    .\start.ps1 -Demo        # 额外造一套演示数据（店家 demo_shop / 玩家 demo_player，密码 Demo12345）
    .\start.ps1 -Reset       # 先删掉开发库再起（改过表结构后必须这么做）
    .\start.ps1 -Demo -Port 9090

  它做了什么、以及为什么这么做，见 docs/部署与启动.md。
#>
[CmdletBinding()]
param(
    [switch]$Demo,
    [switch]$Reset,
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

# ---- 4. 起服务 ----
$url = "http://localhost:$Port"
Write-Host "[4/4] 启动后端 —— 起来后打开 $url 体验" -ForegroundColor Green
Write-Host '      按 Ctrl+C 停止。' -ForegroundColor DarkGray
Write-Host ''

& mvn @mvnArgs
exit $LASTEXITCODE
