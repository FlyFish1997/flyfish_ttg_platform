# AGENTS.md — 在本仓库工作的 Agent 必读（本机环境硬规则）

> 本文件只记「不知道就会踩、踩了很贵」的机器级规则。项目口径与待办见
> [`docs/待办事项.md`](docs/待办事项.md) 与 [`docs/环境约束清单.md`](docs/环境约束清单.md)。

## 1. 不要用 `Invoke-WebRequest` / `Invoke-RestMethod`（本机是 PowerShell 5.1）

2025-12 的 Windows 安全补丁（**KB5071546**）给 Windows PowerShell 5.1 的这两个命令加了
「**安全提醒**」模态框。它会**挂住进程**，必须人工点「是」。

- 取 HTTP 一律用 **node**（`node -e "fetch(...)"`，或写 `.mjs` 脚本）——本机 node 的 TLS 正常。
- 本机地址可用 `curl.exe`；**HTTPS 不要用系统 curl**（schannel 证书问题，实测失败）。
- 万不得已必须用 `Invoke-WebRequest` 时，**每一处都必须带 `-UseBasicParsing`**。
- 兜底：`tools/dev/dismiss-ps51-warning.ps1`（`-Once` 或 `-Watch -Minutes N`）会自动点掉该框。
  **它是保险，不是许可**：仍然按上面三条做。

## 2. Maven 必须带 `-s`（本地仓库在项目内）

- 命令：`cd backend; mvn -B -ntp -s ../.sandbox/settings.xml clean test`
- `-Dmaven.repo.local` **覆盖不了** settings.xml 里的 `<localRepository>`（实测）。
- `.sandbox/settings.xml` 在 `.gitignore` 内，**丢了无法从 git 恢复**；重建内容见
  [`docs/环境约束清单.md`](docs/环境约束清单.md) §4。
- 本机 DSH 会把带 `2>&1 |` 的命令报成 exit code 1（真实退出码可能为 0）：
  **判成败看日志里的 `BUILD SUCCESS` 与 `Tests run:`**。

## 3. PowerShell 5.1 的文本编码

- 仓库里的 `.ps1` **必须带 UTF-8 BOM**，否则中文被当 ANSI 读、还会吞引号。
- 一次性脚本（`.probe/` 下）建议 **ASCII-only**。
- 「行数」在本机不可靠（同一份字节 node 与 PowerShell 数出来不同）：引用位置用
  **函数名 / 内容模式 + SHA256**，不要用行号。

## 4. 清理目录的纪律

- `.probe/`、`.m2repo/`、`.sandbox/`、`backend/target/`、`backend/data/` 都在 `.gitignore` 里。
- 清理时**只删显式列出的路径**，逐条校验绝对路径；**不要用通配**。
- 删 `.probe/` 里的 worktree 要用 `git worktree remove`。
- 2026-10-14 实测：清理 `.probe/` 时误删 `.sandbox/settings.xml`，全部 `mvn` 立刻失败。

## 5. 完成判据是「测试跑绿」

- 后端：`mvn clean test` 全绿（退出码 0）才算完；前端：`vue-tsc --noEmit` 与 `vite build` 退出码 0，
  界面改动还要跑 `node frontend/e2e/smoke.mjs`（真浏览器）。
- 不得用「引用上游结论」代替在最终版本上复跑。

### 5.1 但「测试跑绿」**不等于**「用户能用」（2026-11-10 补，批次 90 栽过）

批次 90（MCP OAuth）后端 1462 条测试全绿、7 个 REST 端点就绪，Lead 报了「批次已完成」——
**实际用户根本打不开「我的授权」页**：两个前端页面从未派出，任务卡一直躺在板上 `pending`。
「测试跑绿」只证明**接口符合契约**，不证明**人能做那件事**。

所以收尾前必须再走三道闸，缺一道就不得报「已完成」：

1. **契约里有「用户操作路径」一节**：从登录到完成目标，逐步写清点哪里。
   任何一步**没有界面**，就在冻结时当批写成「本批不做」，不要在收尾时才发现。
2. **收尾提交前对账任务板**：本批范围内的 `pending` / `ready` 任务卡**逐张**给结论——
   「已完成」或「推迟 + 理由 + 下一批编号」。不许有卡悬着而报告说全做完了。
3. **验收单里有真浏览器那一行**：凡涉及用户操作的功能，必须有一行
   「在真浏览器里能完成该动作」的判据。做不了这行，就只能报
   **「后端已完成，界面未做」**，不得报「已完成」。

> 一句话记法：**「接口通了」和「人能用」是两件事，报告里必须分开写。**

## 6. 执行策略与完整性标签（2026-10-18 已修，别退回）

- 本机 PowerShell 5.1 执行策略已设 **`CurrentUser = RemoteSigned`**（待办 E1 已修）：`.ps1` 可直接跑，
  `pnpm` / `npm` 的 `.ps1` 包装也能加载。**不要把执行策略改回 `Undefined`**，否则脚本与 `pnpm.ps1` 立刻被拒。
- 若某个 `.ps1` 报 **`not digitally signed`**（不是「禁止运行脚本」），是**该文件带 Low 完整性标签**：
  `icacls <文件>` 的 `Mandatory Label` 行会显示 `Low`（`-ExecutionPolicy Bypass` 能跑、`Unrestricted` 报
  `AuthorizationManager check failed`）。**新建文件会继承所在目录的标签**，所以别在带 Low 标签的目录里新建 `.ps1`。
  修法与清法见 [`docs/环境约束清单.md`](docs/环境约束清单.md) §4.2。

## 7. 文档归档约定（2026-11-01 起）

- **批次过程性文档**（`批次N-验证报告.md` / `批次N-复验报告.md` / `复验记录` / `收尾验证记录` /
  `覆盖补强验证记录` / `冻结稿`）**一律放 [`docs/批次文档/`](docs/批次文档/README.md)**，不得再放 `docs/` 根。
- **项目文档**（技术方案 / 业务规则契约 / 表设计总览 / 接口契约 / 部署与启动 / 待办事项 /
  环境约束清单 / 验收单 / AI 托管设计 / AI 中心协议 / MCP 适配层）保持在 `docs/` 根目录。
- **引用写法**：仓库其它位置写 `docs/批次文档/批次N-xxx.md`；该目录内部互相引用写 `./批次N-xxx.md`，
  引用 `docs/` 根项目文档写 `../接口契约.md`，引用仓库根文件写 `../../README.md`。
