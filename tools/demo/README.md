# 演示数据

为演示库（`backend/data`）生成可由界面验收的完整数据集，全部通过真实 HTTP 接口写入。

## 生成步骤

```powershell
# 1. 启动独立演示实例（只在需要空库重建时使用 -Reset）
.\start.ps1 -Demo -Reset -WithFrontend

# 2. 生成 6 张角色立绘（Qwen-Image-2.1，可跳过）
pwsh -NoProfile -File tools/demo/gen-portraits.ps1

# 3. 写入完整演示数据；按名称查重，可重复执行
node tools/demo/seed-full-demo.mjs

# 4. 只读核对写入结果
node tools/demo/verify-full-demo.mjs
```

视野闸门专项数据可另执行 `node tools/demo/seed-vision-demo.mjs`。

## 数据集

- 剧本 8 章；8 张 12×10 地图，含 8 种地形、格增减益与 8 栋建筑。
- 8 名 NPC、2 张玩家卡、6 个固定物建筑；6 名 NPC 带立绘。
- 8 个技能、6 个天赋、14 件物品、6 个增减益；4 名 NPC 带配装。
- 1 个进行中战役，含 3 场场次、出勤、已结算行动顺序与全部角色落位。
- 玩家仓库、物品商店与战役章节进度样例。

## 规则

- 造数失败时脚本以退出码 1 结束；立绘等可选部分缺失只告警。
- 物品先放入背包或装备，再将 NPC 拉入战役；入团时才创建战役镜像，入团后的能力与物品调整不会写入既有镜像。
- 立绘默认只生成缺失文件；需要重生时给 `gen-portraits.ps1` 加 `-Force`。
