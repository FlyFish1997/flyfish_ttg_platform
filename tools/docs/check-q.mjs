#!/usr/bin/env node
/**
 * 契约「待确认清单」的一致性检查。
 *
 * ## 为什么要有这个脚本
 *
 * Q 清单是手工维护的，而我在这个项目里**已经犯过两次同类错误**：
 * 1. 全量重写 `业务规则契约.md` 时**丢掉了一条 Q**（Q-14），当时完全看不出来；
 * 2. 把 Q-55 标成"已答"之后，**忘了从待确认清单里删掉那一行**，声明条数与实际条数对不上。
 *
 * 两次都是"看着没问题"的错。而用临时手敲的命令来查，本身就不可靠——
 * 就在固化这个脚本之前，那条手敲命令还把文档开头**变更日志里的 `**Q-55**`** 也算进了清单，
 * 报出一个假的红。所以把判据写成可执行的、并且**把节的范围划清楚**。
 *
 * ## 四条判据（任一条不满足 → 退出码 1）
 *
 * 1. 声明条数 == 待确认清单内实际列出的 distinct 编号数；
 * 2. 清单内编号不重复；
 * 3. **同一条不会既已答又待在清单里**；
 * 4. **已答 ∪ 待确认 == 1..最大编号**（连续无缺号）——这条能直接抓住"丢掉一条 Q"。
 *
 * 只统计**各节范围内**的内容：正文里的交叉引用 `（Q-43）`、变更日志里的 `**Q-55**`
 * 都不算数。这正是"手敲命令"与"脚本"的区别所在。
 */
import { readFileSync } from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const here = path.dirname(fileURLToPath(import.meta.url));
const contractPath = path.resolve(here, '../../docs/业务规则契约.md');

const lines = readFileSync(contractPath, 'utf8').split(/\r?\n/);

const problems = [];
const check = (ok, message) => {
  if (!ok) problems.push(message);
};

/** 取 [fromMatch, toMatch) 之间的行；两个参数都是行首正则。 */
function section(fromMatch, toMatch, label) {
  const start = lines.findIndex((line) => fromMatch.test(line));
  if (start < 0) {
    problems.push(`找不到小节：${label}`);
    return '';
  }
  let end = lines.length;
  for (let i = start + 1; i < lines.length; i++) {
    if (toMatch.test(lines[i])) {
      end = i;
      break;
    }
  }
  return lines.slice(start + 1, end).join('\n');
}

// ---- 待确认清单：从「## 9.」到「### 已答（存档）」 ----
const openSection = section(/^##\s*9\./, /^###\s*已答/, '## 9. 待确认清单');
// ---- 已答：从「### 已答（存档）」到下一个二级标题 ----
const answeredSection = section(/^###\s*已答/, /^##\s/, '### 已答（存档）');

const declaredMatch = openSection.match(/共\s*(\d+)\s*条/);
check(declaredMatch, '待确认清单里找不到「共 N 条」的声明');
const declared = declaredMatch ? Number(declaredMatch[1]) : 0;

// 清单行形如：| **Q-43** | 问题… |
const openIds = [...openSection.matchAll(/\|\s*\*\*Q-(\d+)\*\*\s*\|/g)].map((m) => Number(m[1]));
// 已答那节里混了两种格式：多数是 **Q-48 一句话口径**，早期几条是裸的 Q-01 双轨独立。
// 所以粗体前缀必须是可选的——把这条写进注释，免得下次又只认一种。
const answeredIds = [...answeredSection.matchAll(/(?:\*\*)?Q-(\d+)\s/g)].map((m) => Number(m[1]));

const duplicates = [...new Set(openIds.filter((id, i) => openIds.indexOf(id) !== i))];
check(duplicates.length === 0, `待确认清单里编号重复：${duplicates.join(', ')}`);

const overlap = openIds.filter((id) => answeredIds.includes(id));
check(overlap.length === 0, `同一条既已答、又留在待确认清单里：${overlap.join(', ')}`);

check(openIds.length === declared, `声明 ${declared} 条，清单里实际 ${openIds.length} 条`);

const allIds = [...new Set([...openIds, ...answeredIds])].sort((a, b) => a - b);
const missing = [];
for (let i = 1; i <= (allIds.at(-1) ?? 0); i++) {
  if (!allIds.includes(i)) missing.push(i);
}
check(missing.length === 0, `编号不连续，缺：${missing.join(', ')}`);

if (problems.length > 0) {
  console.error(`[q-check] 不通过（${problems.length} 项）：`);
  for (const p of problems) console.error(`  - ${p}`);
  process.exit(1);
}

console.log(`[q-check] 通过：待确认 ${openIds.length} 条（声明 ${declared}）`
  + `、已答 ${answeredIds.length} 条、编号 1..${allIds.at(-1)} 连续无缺号`);
