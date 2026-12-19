<#
  一键启动后端（开发用）。

  用法：
    .\start.ps1                    # 起后端，控制台/库都用开发默认值
    .\start.ps1 -WithFrontend      # 同时在后台起前端（一条命令就能用界面）
    .\start.ps1 -Demo              # 额外造演示数据 + **验收数据**（见下）
    .\start.ps1 -Reset             # 先删掉开发库再起（仅用于确实不要旧数据的空库重建；执行前会先做端口预检）
                                   # 表结构变更默认不用 -Reset：启动时 SchemaMigrator 自动执行增量迁移并先备份
    .\start.ps1 -Demo -Reset -WithFrontend
    .\start.ps1 -Demo -Port 8001

  **交付验收用**（库干净、只留本批数据）：
    .\start.ps1 -Acceptance -Reset -WithFrontend
        = 造账号 / 定义 / 仓库 / **验收数据集**，**跳过**老演示数据集
          （迷雾灯塔剧本 / 书架 / 在途战役 / 场次 / 战斗 / 演示卡落位）→
          「战役管理」里只有「验收·三章战役」，不会有旧批次的东西干扰验收。
  **冒烟用**（独立库 + 独立端口，绝不污染验收库）：
    .\start.ps1 -Smoke -Reset -WithFrontend
        = 库 backend\data-smoke、后端 9091、前端 5174、AI 中心已开；
          然后：$env:E2E_BASE="http://127.0.0.1:5174"; node frontend/e2e/smoke.mjs

  -Demo / -Acceptance 造的数据，账号密码都是 Demo12345：
    ① 演示数据：店家 demo_shop / 玩家 demo_player（「迷雾灯塔·在途团」等，冒烟判据依赖它）
       —— **-Acceptance 时跳过这一段**
    ② **验收数据**（批次 63，名字都以「验收·」开头，专门给用户手测）：
       - 店家 demo_shop、玩家 demo_player + **demo_player2**
       - 剧本「验收·三章剧本」（3 章）/ 书架「验收·书架」/ 每章一张地图
       - 战役「验收·三章战役」：**1 个 NPC + 2 个玩家** 三张卡（**都是 5 级**，
         物品 / 装备 / 天赋 / 技能 / 属性**各不相同**）
       - 进度 = **第一章末尾**；**第二章地图已建好**（可进入，不预站人）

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
    # 批次 63 返工（用户 2026-11-01）：
    #   -Acceptance 只造「本批验收数据集」，跳过老演示数据集（迷雾灯塔…），用于**交付验收**；
    #   -Smoke      用**独立库 + 独立端口**（9091 / 前端 5174）跑冒烟，绝不污染验收库。
    [switch]$Acceptance,
    [switch]$Smoke,
    [int]$Port = 0,
    [int]$FrontendPort = 0
)

$ErrorActionPreference = 'Stop'
$repoRoot = $PSScriptRoot
$backend  = Join-Path $repoRoot 'backend'

# ---- 端口与数据目录：普通 / 冒烟两套，互不重叠 ---------------------------------
#  普通（验收用）：后端 8001、前端 9090、库 `backend\data`
#  冒烟（-Smoke）：后端 9091、前端 5174、库 `backend\data-smoke`（**单独一个目录**，
#                  这样 `-Reset` 永远不会把另一套库删掉）
if (-not $PSBoundParameters.ContainsKey('Port')) {
    $Port = if ($Smoke) { 9091 } else { 8001 }
}
if (-not $PSBoundParameters.ContainsKey('FrontendPort')) {
    $FrontendPort = if ($Smoke) { 5174 } else { 9090 }
}
$dataDir = if ($Smoke) { Join-Path $backend 'data-smoke' } else { Join-Path $backend 'data' }
if ($Smoke -and -not $Demo -and -not $Acceptance) {
    # 冒烟脚本依赖老演示数据集（迷雾灯塔 / 在途战役 / 战斗 / 落位），所以 -Smoke 隐含 -Demo
    Write-Host '[提示] -Smoke 隐含 -Demo（冒烟判据依赖演示数据）' -ForegroundColor DarkGray
    $Demo = $true
}
if ($Acceptance) {
    # 验收数据集本身就是演示数据的一部分，所以 -Acceptance 隐含 -Demo
    $Demo = $true
}
$settings = Join-Path $repoRoot '.sandbox\settings.xml'

if (-not (Test-Path $settings)) {
    Write-Warning "找不到 $settings —— 没有它 Maven 会去公网仓库。若你的环境本来就能联网，可以忽略。"
    $settings = $null
}

# ---- 0. 预检：目标端口不得已被占用 ----------------------------------------
# ⚠️ 这一步**必须在删开发库之前**（批次 63 的故障实证，2026-11-01）：
#   后端用 `jdbc:h2:file:./data/flyfish;AUTO_SERVER=TRUE`。同一个库被第二个进程打开时，
#   H2 不是报错，而是**连到第一个进程提供的共享服务**上。
#   于是一个**忘了关的旧后端**会让 `-Reset` 变成这样：
#     ① `Remove-Item backend\data` 成功（H2 用 FILE_SHARE_DELETE 打开库文件，文件被删了句柄还活着）；
#     ② 旧进程继续在**已删除的文件**上跑，并不断重写 `flyfish.lock.db`；
#     ③ 新进程连到旧实例的库 → `create table if not exists` 静默跳过（老表结构）→
#        `comment on column public.t_scenario.cover_url` 报 `Column "COVER_URL" not found`；
#     ④ 报错完全看不出真正原因，而且旧实例的库**已经被删了**（等于数据没了）。
#   所以先在端口上把它们拦下来，输出「是哪个进程、怎么停」。
$portTaken = $null
$portProbeOk = $false
try { $portProbeOk = [bool](Get-Command Get-NetTCPConnection -ErrorAction SilentlyContinue) } catch { $portProbeOk = $false }
if ($portProbeOk) {
    $portTaken = Get-NetTCPConnection -State Listen -LocalPort $Port -ErrorAction SilentlyContinue | Select-Object -First 1
}
if ($portTaken) {
    $ownerId = $portTaken.OwningProcess
    $ownerName = '未知进程'
    $ownerCmd = ''
    try {
        $proc = Get-Process -Id $ownerId -ErrorAction SilentlyContinue
        if ($proc) { $ownerName = $proc.ProcessName }
        $wmi = Get-CimInstance Win32_Process -Filter "ProcessId=$ownerId" -ErrorAction SilentlyContinue
        if ($wmi) { $ownerCmd = [string]$wmi.CommandLine }
    } catch { }

    Write-Host ''
    Write-Host "✗ 端口 $Port 已被占用，已中止（**没有**删开发库）。" -ForegroundColor Red
    Write-Host "  占用进程：PID $ownerId（$ownerName）" -ForegroundColor Yellow
    if ($ownerCmd -match 'flyfish|FlyfishPrdApplication') {
        Write-Host '  这个进程看起来就是**本项目的后端**（很可能是一个忘了关的旧实例）。' -ForegroundColor Yellow
        Write-Host '  它仍握着开发库；此时加 -Reset 会删掉库文件、再连回它的老库，报错会是' -ForegroundColor Yellow
        Write-Host '  `Column "COVER_URL" not found` 这种看不懂的形式（批改表结构后尤其明显）。' -ForegroundColor Yellow
    }
    Write-Host ''
    Write-Host '  怎么继续（二选一）：' -ForegroundColor Green
    Write-Host "    ① 先停掉旧实例，再重跑本脚本：Stop-Process -Id $ownerId -Force" -ForegroundColor Green
    Write-Host "       （或在旧实例那个窗口按 Ctrl+C）" -ForegroundColor Green
    if ($Reset) {
        Write-Host '    ② 换端口**不能**代替 ①：两个实例共用同一个 H2 开发库（AUTO_SERVER），' -ForegroundColor Yellow
        Write-Host '       而 -Reset 要删的就是那个库 —— 必须先停掉旧实例。' -ForegroundColor Yellow
    } else {
        Write-Host "    ② 不想停旧实例就换个端口：.\start.ps1 -Port 8002 …" -ForegroundColor Green
        Write-Host '       （前端代理会自动跟着换；两个实例共用同一个 H2 开发库，AUTO_SERVER 支持）' -ForegroundColor DarkGray
    }
    Write-Host ''
    exit 1
}
if (-not $portProbeOk) {
    Write-Host "[0/4] 无法探测端口（缺 NetTCPIP 模块 / Get-NetTCPConnection 不可用），跳过占用预检" -ForegroundColor Yellow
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
    Write-Host '[2/4] 保留开发库（启动时自动执行未应用的增量迁移；仅确实要空库重建才加 -Reset）'
    Write-Host '      迁移前自动备份到 <库名>.backups/；改表请新增 db/migration/V{n}__*.sql（见 docs/数据库迁移.md）' -ForegroundColor DarkGray
}

# ---- 3. 组装启动参数 ----
Write-Host '[3/4] 准备启动参数 ……' -ForegroundColor Cyan
$mvnArgs = @('-B', '-ntp')
if ($settings) { $mvnArgs += @('-s', $settings) }
$mvnArgs += @('-f', 'backend/pom.xml', 'spring-boot:run')

$env:APP_DEMO_ENABLED = if ($Demo) { 'true' } else { 'false' }
if ($Port -ne 8001) { $env:SERVER_PORT = "$Port" }

# 批次 63 返工：验收库 / 冒烟库两套的差异全部走环境变量，不写死在任何代码里。
if ($Acceptance) {
    $env:APP_DEMO_ACCEPTANCE_ONLY = 'true'
} else {
    Remove-Item Env:\APP_DEMO_ACCEPTANCE_ONLY -ErrorAction SilentlyContinue
}
if ($Smoke) {
    # 独立库：`backend\data-smoke`（`-Reset` 只删这个目录，绝不动验收库 `backend\data`）
    $env:SPRING_DATASOURCE_URL = 'jdbc:h2:file:./data-smoke/flyfish;AUTO_SERVER=TRUE'
    # 批次 39 / 45 的冒烟判据要求 AI 中心可用（stub 由 smoke.mjs 自己拉起在 18991）
    $env:APP_AI_CENTER_ENABLED = 'true'
    $env:APP_AI_CENTER_BASE_URL = 'http://127.0.0.1:18991'
    $env:APP_AI_CENTER_SECRET = 'dev-smoke'
}

# CORS 白名单必须包含**实际用到的前端源**。批次 63 实证：换了前端端口却没加白名单，
# 真浏览器里每个请求都被 `Invalid CORS request` 拒掉 → 92 条里 89 条红，
# 而且报错长得像"登录坏了"，很难往 CORS 上想（默认前端源只有 9090）。
if ($FrontendPort -ne 9090) {
    $env:APP_CORS_ALLOWED_ORIGINS =
        "http://localhost:9090,http://127.0.0.1:9090,http://localhost:$FrontendPort,http://127.0.0.1:$FrontendPort"
} else {
    Remove-Item Env:\APP_CORS_ALLOWED_ORIGINS -ErrorAction SilentlyContinue
}

Write-Host "      demo 数据：$($env:APP_DEMO_ENABLED)"
if ($Acceptance) {
    Write-Host '      库形态：**只造验收数据集**（跳过老演示数据集：迷雾灯塔 / 在途战役 / 战斗 / 落位）' -ForegroundColor Green
}
if ($Smoke) {
    Write-Host "      库形态：**冒烟专用**（库 data-smoke，端口 $Port，前端 $FrontendPort，AI 中心已开）" -ForegroundColor Yellow
    Write-Host '      冒烟命令：$env:E2E_BASE="http://127.0.0.1:'$FrontendPort'"; node frontend/e2e/smoke.mjs' -ForegroundColor DarkGray
}
if ($Demo) { Write-Host '      演示账号：demo_shop / demo_player / demo_player2，密码都是 Demo12345' -ForegroundColor Green }

# ---- 3.5 可选：先把前端在后台起起来（-WithFrontend；后端仍在前台）----
#  契约见 docs/接口契约.md §21.2。前端起不来**不得**连累后端，一律降级为打印补救命令后继续。
if ($WithFrontend) {
    Write-Host '[前端] 在后台启动前端 ……' -ForegroundColor Cyan
    $frontendDir = Join-Path $repoRoot 'frontend'
    $probeDir    = Join-Path $repoRoot '.probe'
    $frontendUrl = "http://127.0.0.1:$FrontendPort"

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
        $listening = Get-NetTCPConnection -State Listen -LocalPort $FrontendPort -ErrorAction SilentlyContinue
    }
    if ($listening) {
        Write-Host "      $FrontendPort 已在运行，跳过启动（$frontendUrl）" -ForegroundColor Yellow
    } elseif (-not (Test-Path (Join-Path $frontendDir 'node_modules'))) {
        Write-Host '      frontend/node_modules 不存在，跳过前端（后端照常起）。补救：' -ForegroundColor Yellow
        Write-Host '        cd frontend; pnpm.cmd install' -ForegroundColor Yellow
    } else {
        # 用 pnpm.cmd：跨 shell 稳定（脚本里写死，不改）
        $pnpmExe = (Get-Command pnpm.cmd -ErrorAction SilentlyContinue).Source
        if (-not $pnpmExe) {
            Write-Host '      PATH 里找不到 pnpm.cmd，跳过前端（后端照常起）。补救：' -ForegroundColor Yellow
            Write-Host '        cd frontend; pnpm.cmd install' -ForegroundColor Yellow
        } else {
            try {
                if (-not (Test-Path $probeDir)) { New-Item -ItemType Directory -Path $probeDir | Out-Null }
                $outLog = Join-Path $probeDir 'frontend-dev.out.log'
                $errLog = Join-Path $probeDir 'frontend-dev.err.log'
                # `-Port 8002` 这类非 8001 后端：Vite 代理默认仍指 8001 → 界面会静默打错后端。
                # 子进程**继承**父进程当前环境，所以在 Start-Process 之前设好即可（批次 13 验证者的发现①）。
                $proxyTarget = "http://127.0.0.1:$Port"
                $env:VITE_PROXY_TARGET = $proxyTarget
                try {
                    # 直接调 `node node_modules/vite/bin/vite.js`，**不再经 `pnpm run dev` 转发**。
                    #
                    # 批次 64 实证：`pnpm run dev -- --port 5174 --strictPort` 在 pnpm 10 上会把
                    # `--` **原样**传给 vite（实测启动日志 `$ vite "--" "--port" "5174"`），
                    # vite 忽略这些参数、仍旧起在默认 9090 —— 于是「换了前端端口」这件事静默失败，
                    # 而表面上一切正常（9090 起来了、代理已指向新后端），极难发现。
                    # 直接调 vite 既能确定性地传参，也少一层包装进程（停的时候不用 /T 连子进程）。
                    $nodeExe = (Get-Command node -ErrorAction SilentlyContinue).Source
                    if (-not $nodeExe) { throw 'PATH 里找不到 node' }
                    $viteEntry = Join-Path $frontendDir 'node_modules\vite\bin\vite.js'
                    if (-not (Test-Path $viteEntry)) { throw "找不到 $viteEntry" }
                    $fe = Start-Process -FilePath $nodeExe `
                            -ArgumentList @($viteEntry, '--port', "$FrontendPort", '--strictPort') `
                            -WorkingDirectory $frontendDir `
                            -RedirectStandardOutput $outLog -RedirectStandardError $errLog `
                            -WindowStyle Hidden -PassThru
                } finally {
                    Remove-Item Env:\VITE_PROXY_TARGET -ErrorAction SilentlyContinue
                }
                Write-Host "      前端已在后台启动：$frontendUrl（PID $($fe.Id)，首次要几秒才可访问）" -ForegroundColor Green
                # 关窗口只停后端；把停前端的准确命令直接打在屏幕上，省得去翻文档。
                Write-Host "      停前端：Stop-Process -Id $($fe.Id) -Force（或按端口：Stop-Process -Id (Get-NetTCPConnection -State Listen -LocalPort $FrontendPort).OwningProcess -Force）" -ForegroundColor DarkGray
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
