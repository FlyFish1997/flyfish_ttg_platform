<#
  一键停止（开发用）——与 start.ps1 对称。

  用法：
    .\stop.ps1                     # 停普通那套（后端 8001 + 前端 9090）
    .\stop.ps1 -Smoke              # 停冒烟那套（后端 9091 + 前端 5174）
    .\stop.ps1 -All                # 两套都停
    .\stop.ps1 -WhatIf             # 只列出会停哪些进程，**不动手**

  只停「本仓库的进程」：
    - 后端：命令行含 FlyfishTtgPlatformApplication，或是 spring-boot:run + 本仓库的 backend/pom.xml
    - 前端：命令行含本仓库的 node_modules/vite/bin/vite.js
  端口上若蹲着**别的程序**（例如你自己另起的 Vite、或系统服务），一律跳过并打印出来，
  不按端口盲杀——那是按端口停的固有代价，本脚本刻意不付。

  它**不删库**：数据目录（backend\data / backend\data-smoke）原样保留。
  要清库请用 start.ps1 的 -Reset。

  为什么需要它：start.ps1 加 -WithFrontend 时，前端是 Start-Process -WindowStyle Hidden
  起的**独立进程**，关掉后端那个窗口不会带走它（契约 §21.2 的刻意设计）。
   于是很容易留下「后端停了、9090 还活着」或反过来——两个都活着时再跑 -Reset 会踩 H2
  共享库那个坑（见 start.ps1 头部注释）。

  退出码：0 = 停完且目标端口已释放；1 = 还有本仓库进程没停掉。
#>
[CmdletBinding()]
param(
    # 停冒烟那套（9091 / 5174）；不加 = 普通那套（8001 / 9090）
    [switch]$Smoke,
    # 两套都停
    [switch]$All,
    # 只预演：打印会停什么，不真停
    [switch]$WhatIf
)

$ErrorActionPreference = 'Stop'
$repoRoot = $PSScriptRoot

# ---- 目标端口：与 start.ps1 完全对应 -------------------------------------------
#   普通：后端 8001、前端 9090
#   冒烟：后端 9091、前端 5174
if ($All) {
    $ports = @(8001, 9090, 9091, 5174)
    $label = '普通 + 冒烟（两套）'
} elseif ($Smoke) {
    $ports = @(9091, 5174)
    $label = '冒烟（-Smoke）'
} else {
    $ports = @(8001, 9090)
    $label = '普通'
}

Write-Host ''
Write-Host "== 停止 $label ==" -ForegroundColor Cyan
Write-Host "   目标端口：$($ports -join ' / ')" -ForegroundColor DarkGray
if ($WhatIf) {
    Write-Host '   [预演模式] 只列出，不真停' -ForegroundColor Yellow
}

# ---- 端口探测能力（与 start.ps1 同一套降级纪律）--------------------------------
#   Get-NetTCPConnection 属于 NetTCPIP 模块。缺模块时「命令不存在」是终止性错误，
#   -ErrorAction SilentlyContinue 抑制不了它，所以先探测可用性再决定走哪条路。
$portProbeOk = $false
try { $portProbeOk = [bool](Get-Command Get-NetTCPConnection -ErrorAction SilentlyContinue) } catch { $portProbeOk = $false }
if (-not $portProbeOk) {
    Write-Host '   无法探测端口（缺 NetTCPIP 模块），改用命令行匹配进程' -ForegroundColor Yellow
}

# ---- 判定「这个进程是不是本仓库的」--------------------------------------------
#   为什么按命令行判而不是只看端口：端口可能是别人的程序；
#   而本仓库的进程也可能在**别的端口**上（start.ps1 -Port 8002）。
function Test-IsRepoProcess {
    param([string]$CommandLine)

    if ([string]::IsNullOrWhiteSpace($CommandLine)) { return $false }

    # 后端：Spring Boot 主类，或 spring-boot:run 且指向本仓库 pom
    if ($CommandLine -match 'com\.flyfish\.prd\.FlyfishTtgPlatformApplication') { return $true }
    if ($CommandLine -match 'spring-boot:run' -and $CommandLine -match 'backend[\\/]pom\.xml') { return $true }

    # 前端：本仓库的 vite 入口（路径里带 frontend/node_modules/vite/bin/vite.js）
    if ($CommandLine -match 'vite\.js' -and $CommandLine -match 'node_modules') { return $true }

    return $false
}

#   只扫 java.exe / node.exe：PowerShell 自己的命令行里常常带着仓库路径
#   （例如本脚本的路径），按字符串匹配会把「正在跑的检查命令」当成目标进程。
$scanNames = @('java.exe', 'node.exe')

# ---- 收集候选：端口监听者 + 命令行匹配 ----------------------------------------
$candidates = @{}
$otherListeners = @()

if ($portProbeOk) {
    foreach ($p in $ports) {
        $conns = Get-NetTCPConnection -State Listen -LocalPort $p -ErrorAction SilentlyContinue
        foreach ($conn in $conns) {
            $procId = [int]$conn.OwningProcess
            if ($procId -le 0) { continue }
            $wmi = Get-CimInstance Win32_Process -Filter "ProcessId=$procId" -ErrorAction SilentlyContinue
            if (-not $wmi) { continue }
            if (Test-IsRepoProcess -CommandLine ([string]$wmi.CommandLine)) {
                $candidates[$procId] = @{ Id = $procId; Name = $wmi.Name; Cmd = [string]$wmi.CommandLine; Port = $p }
            } else {
                $otherListeners += @{ Id = $procId; Name = $wmi.Name; Cmd = [string]$wmi.CommandLine; Port = $p }
            }
        }
    }
}

# 命令行扫描：覆盖「没在目标端口上」的本仓库进程（例如 start.ps1 -Port 8002）
# 只扫 java.exe / node.exe，不遍历全部进程的 CommandLine（慢且易触发权限问题）
foreach ($name in $scanNames) {
    $procs = Get-CimInstance Win32_Process -Filter "Name='$name'" -ErrorAction SilentlyContinue
    foreach ($proc in $procs) {
        if (-not (Test-IsRepoProcess -CommandLine ([string]$proc.CommandLine))) { continue }
        $procId = [int]$proc.ProcessId
        if ($candidates.ContainsKey($procId)) { continue }
        $candidates[$procId] = @{ Id = $procId; Name = $proc.Name; Cmd = [string]$proc.CommandLine; Port = $null }
    }
}

# ---- 报告「不是本仓库、但占着目标端口」的进程 ---------------------------------
if ($otherListeners.Count -gt 0) {
    Write-Host ''
    Write-Host '   以下进程占着目标端口，但**不是本仓库的**，已跳过（不盲杀）：' -ForegroundColor Yellow
    foreach ($o in $otherListeners) {
        Write-Host "     PID $($o.Id)（$($o.Name)）在端口 $($o.Port)" -ForegroundColor Yellow
        if ($o.Cmd) { Write-Host "       $($o.Cmd)" -ForegroundColor DarkGray }
    }
    Write-Host '   确认要停它们就手动：Stop-Process -Id <PID> -Force' -ForegroundColor DarkGray
}

# ---- 没有可停的 ---------------------------------------------------------------
if ($candidates.Count -eq 0) {
    Write-Host ''
    Write-Host '   没有找到本仓库的进程——已经是停的状态。' -ForegroundColor Green
    exit 0
}

# ---- 逐个停 -------------------------------------------------------------------
Write-Host ''
Write-Host "   找到 $($candidates.Count) 个本仓库进程：" -ForegroundColor Cyan
foreach ($key in $candidates.Keys) {
    $c = $candidates[$key]
    # 后端有两种进程：Maven 父进程（spring-boot:run）与真正的 Spring Boot JVM。
    # 停后端时两者都要停——只停父进程会留下孤儿 JVM 占着原后端端口。
    if ($c.Name -eq 'java.exe' -and $c.Cmd -match 'FlyfishTtgPlatformApplication') { $role = '后端' }
    elseif ($c.Name -eq 'java.exe') { $role = '后端（Maven 父进程）' }
    elseif ($c.Name -eq 'node.exe') { $role = '前端' }
    else { $role = '进程' }
    $portText = if ($c.Port) { "端口 $($c.Port)" } else { '非目标端口' }
    Write-Host "     [$role] PID $($c.Id)（$($c.Name)，$portText）" -ForegroundColor White
    if ($c.Cmd) {
        $short = if ($c.Cmd.Length -gt 150) { $c.Cmd.Substring(0, 150) + '…' } else { $c.Cmd }
        Write-Host "       $short" -ForegroundColor DarkGray
    }
}

if ($WhatIf) {
    Write-Host ''
    Write-Host '   [预演模式] 以上进程**没有**被停止。去掉 -WhatIf 才会真停。' -ForegroundColor Yellow
    exit 0
}

Write-Host ''
foreach ($key in $candidates.Keys) {
    $c = $candidates[$key]
    try {
        Stop-Process -Id $c.Id -Force -ErrorAction Stop
        Write-Host "     已停止 PID $($c.Id)" -ForegroundColor Green
    } catch {
        Write-Host "     停止 PID $($c.Id) 失败：$($_.Exception.Message)" -ForegroundColor Red
    }
}

# ---- 等端口释放（H2 的文件句柄释放要一点时间）----------------------------------
Start-Sleep -Seconds 2

# ---- 复核：目标端口应已无监听 -------------------------------------------------
$stillListening = @()
if ($portProbeOk) {
    foreach ($p in $ports) {
        $conns = Get-NetTCPConnection -State Listen -LocalPort $p -ErrorAction SilentlyContinue
        foreach ($conn in $conns) {
            $stillListening += $p
        }
    }
}

Write-Host ''
if ($stillListening.Count -gt 0) {
    Write-Host "   端口仍在监听：$(($stillListening | Sort-Object -Unique) -join ' / ')" -ForegroundColor Yellow
    Write-Host '   可能是别的程序（见上面的「已跳过」列表），或刚停的进程还没完全退出。' -ForegroundColor Yellow
    Write-Host '   再等几秒重跑本脚本即可确认。' -ForegroundColor DarkGray
} else {
    Write-Host "   端口已释放：$($ports -join ' / ')" -ForegroundColor Green
}

# ---- 复核：还有没有本仓库进程残留 ---------------------------------------------
$left = @()
foreach ($name in $scanNames) {
    $procs = Get-CimInstance Win32_Process -Filter "Name='$name'" -ErrorAction SilentlyContinue
    foreach ($proc in $procs) {
        if (Test-IsRepoProcess -CommandLine ([string]$proc.CommandLine)) {
            $left += "$($proc.ProcessId)（$($proc.Name)）"
        }
    }
}

if ($left.Count -gt 0) {
    Write-Host "   仍有本仓库进程未停：$($left -join '、')" -ForegroundColor Red
    Write-Host '   请手动确认：Stop-Process -Id <PID> -Force' -ForegroundColor Yellow
    exit 1
}

Write-Host '   没有本仓库进程残留。' -ForegroundColor Green
Write-Host ''
exit 0
