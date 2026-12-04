# 批次 149 / Demo 全流程数据：用本机 Qwen-Image-2.1 生成 6 张角色立绘（turbo 8 步 / 512×512）。
# 产物落在 tools/demo/portraits/，由 seed-full-demo.mjs 上传到演示库并绑到角色卡。
# 重跑是幂等的：已存在的文件默认跳过；要重出加 -Force。
param(
    [switch]$Force
)
$ErrorActionPreference = 'Stop'
$repoRoot = Split-Path -Parent (Split-Path -Parent $PSScriptRoot)
$outDir = Join-Path $PSScriptRoot 'portraits'
$exe = 'F:\qwenimage-ncnn-vulkan\qwenimage-ncnn-vulkan.exe'
$model = 'F:\qwenimage-ncnn-vulkan\models\qwenimage21-turbo'
if (-not (Test-Path $exe)) { throw "找不到出图工具：$exe" }
New-Item -ItemType Directory -Force -Path $outDir | Out-Null

$jobs = @(
    @{ name = 'port-harbormaster.png'; prompt = 'Painterly fantasy character portrait, stern middle-aged harbor master in a dark blue wool coat with brass buttons, short grey beard, lantern light, muted teal and amber palette, head and shoulders, clean background, no text' },
    @{ name = 'port-miner.png';      prompt = 'Painterly fantasy character portrait, weathered dwarf mine foreman with soot on his face, leather cap with a candle, thick braided beard, warm underground orange light, head and shoulders, clean background, no text' },
    @{ name = 'port-swamppriest.png';prompt = 'Painterly fantasy character portrait, mysterious swamp priestess in moss-green hooded robe, bone charms and reed braids, pale green mist behind, head and shoulders, clean background, no text' },
    @{ name = 'port-lighthouse.png'; prompt = 'Painterly fantasy character portrait, young lighthouse keeper in a navy raincoat, wind-blown hair, holding a brass spyglass, stormy grey sea light behind, head and shoulders, clean background, no text' },
    @{ name = 'port-bandleader.png'; prompt = 'Painterly fantasy character portrait, sly thief guild leader with a feathered tricorn hat, dark crimson scarf, smirk, candlelit tavern shadows, head and shoulders, clean background, no text' },
    @{ name = 'port-wanderer.png';   prompt = 'Painterly fantasy character portrait, tired wandering mage with astrakhan collar, ink-stained fingers, small floating rune lights, cold violet and parchment palette, head and shoulders, clean background, no text' }
)

foreach ($job in $jobs) {
    $target = Join-Path $outDir $job.name
    if ((Test-Path $target) -and (-not $Force)) {
        Write-Output "SKIP $($job.name)（已存在；要重出加 -Force）"
        continue
    }
    $sw = [System.Diagnostics.Stopwatch]::StartNew()
    $args = @('-m', $model, '-p', $job.prompt, '-s', '512,512', '-l', '8', '-r', '42', '-o', $target)
    & $exe @args 2>&1 | Out-Null
    $code = $LASTEXITCODE
    $sw.Stop()
    if ($code -ne 0) { throw "出图失败：$($job.name) exit=$code" }
    if (-not (Test-Path $target)) { throw "出图失败：$($job.name) 未生成文件" }
    $size = (Get-Item $target).Length
    Write-Output "OK $($job.name) bytes=$size seconds=$([math]::Round($sw.Elapsed.TotalSeconds,1))"
}
Write-Output 'ALL-DONE'
