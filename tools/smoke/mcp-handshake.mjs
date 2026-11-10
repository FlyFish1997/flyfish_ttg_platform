/**
 * MCP 适配层冒烟验证：手写 Streamable-HTTP 的 JSON-RPC 调用，**不依赖任何 MCP 客户端 SDK**。
 *
 * 用法（先按 docs/部署与启动.md 把后端起起来，并带 app.demo.enabled=true）：
 *
 *   node tools/smoke/mcp-handshake.mjs
 *   BASE=http://localhost:9090 node tools/smoke/mcp-handshake.mjs
 *
 * 退出码 0 表示全过。它盯四件事：**匿名必须进不来、且 401 要带 `WWW-Authenticate`**、
 * 带令牌时工具能列能调，以及**新建类写工具真的能建出东西、且能被读口读回来**。
 *
 * ## 入参形状：`create_*` 的参数包在 `input` 里
 *
 * 12 个 `list_*` 是扁平参数（`{"scenarioId":"..."}`），因为工具方法收的是散参数。
 * 8 个 `create_*` 收的是**一个** `McpToolInputs.XxxInput` record，`arguments` 因此是
 * `{"input": {...}}`——工具自己 `tools/list` 回的 `inputSchema.required` 就是 `["input"]`。
 * 写成扁平形状会被客户端侧 schema 校验当场拒（`未找到所需属性"input"`），不会执行到工具内部。
 */
const base = process.env.BASE ?? 'http://localhost:8080';
const endpoint = base + '/mcp';
const PROTOCOL_VERSION = '2025-06-18';

/** 13 个只读工具（whoami 身份自检 + 3 既有 + 9 发现类）。 */
const READ_TOOLS = [
  'whoami',
  'list_my_scenarios', 'list_scenario_chapters', 'list_shelvable_scenarios',
  'list_my_maps', 'list_my_buildings', 'list_my_npc_characters',
  'list_items', 'list_skills', 'list_talents', 'list_races', 'list_professions', 'list_dicts',
];

/** 8 个新建类写工具。名字取自 `@McpTool(name = ...)`，不是方法名。 */
const CREATE_TOOLS = [
  'create_scenario', 'create_scenario_chapter', 'create_map', 'create_building',
  'create_npc_character', 'create_item', 'create_skill', 'create_talent',
];

let token = process.env.TOKEN ?? null;
let sessionId = null;
let pass = 0;
let fail = 0;

function check(name, ok, detail = '') {
  if (ok) { pass++; console.log(`  ok    ${name}`); }
  else { fail++; console.log(`  FAIL  ${name}  ${detail}`); }
}

/** 发一次 JSON-RPC。overrideToken 传 null 表示这次请求不带令牌。 */
async function rpc(method, params, id, overrideToken) {
  const headers = {
    'Content-Type': 'application/json',
    'Accept': 'application/json, text/event-stream',
  };
  const useToken = overrideToken === undefined ? token : overrideToken;
  if (useToken) headers['Authorization'] = 'Bearer ' + useToken;
  if (sessionId) headers['Mcp-Session-Id'] = sessionId;

  const body = { jsonrpc: '2.0', method };
  if (id !== undefined) body.id = id;
  if (params !== undefined) body.params = params;

  const res = await fetch(endpoint, { method: 'POST', headers, body: JSON.stringify(body) });
  const sid = res.headers.get('mcp-session-id');
  if (sid) sessionId = sid;

  const contentType = res.headers.get('content-type') || '';
  // fetch 的 .text() 恒按 UTF-8 解，所以中文不会乱码（不用管 charset 头）
  const text = await res.text();

  // 同一个端点两种响应形状：initialize 回 application/json，tools/* 回 text/event-stream
  let json = null;
  if (contentType.includes('text/event-stream')) {
    for (const line of text.split('\n')) {
      if (!line.startsWith('data:')) continue;
      try {
        const parsed = JSON.parse(line.slice(5).trim());
        if (parsed && parsed.id !== undefined) json = parsed;
      } catch { /* 非 JSON 的 SSE 行 */ }
    }
  } else {
    try { json = JSON.parse(text); } catch { /* 非 JSON */ }
  }
  return { status: res.status, sessionId: sid, contentType, json, text, headers: res.headers };
}

/** 工具返回的是**字符串化的 JSON**，取出来解析。解析不出来就给 null（由断言报错）。 */
function toolJson(result) {
  const text = result?.content?.[0]?.text;
  if (typeof text !== 'string') return null;
  try { return JSON.parse(text); } catch { return null; }
}

console.log(`目标：${endpoint}`);

// ---- 1. 匿名必须被挡 ----
const anon = await rpc('initialize', {
  protocolVersion: PROTOCOL_VERSION, capabilities: {}, clientInfo: { name: 'smoke', version: '1' },
}, 0, null);
check('匿名 initialize 被拒 = 401（MCP starter 自己不鉴权，靠 SecurityConfig 兜）',
  anon.status === 401, `HTTP ${anon.status}`);
// MCP 2025-06-18 MUST #3：401 必须用 WWW-Authenticate 指出受保护资源元数据的地址。
// 客户端的整条引导链（401 → 读元数据 → 找授权服务器 → 授权）就靠这个头起步；
// 缺了它客户端只会报「无法认证」，排查成本极高。
check('匿名 401 带 WWW-Authenticate 且指向受保护资源元数据（MCP MUST #3）',
  (anon.headers.get('www-authenticate') || '').includes('resource_metadata='),
  `WWW-Authenticate=${anon.headers.get('www-authenticate')}`);
sessionId = null;   // 被拒时不该留下会话

if (anon.status !== 401) {
  console.log('\n❌ 匿名能进 MCP 端点——这是严重问题，后面的检查没有意义，直接退出。');
  process.exit(2);
}

// ---- 2. 取令牌 ----
if (!token) {
  const login = await fetch(base + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ loginName: 'demo_shop', password: 'Demo12345' }),
  }).then((r) => r.json()).catch(() => null);
  token = login?.data?.token;
  if (!token) {
    console.log('\n拿不到 demo_shop 的令牌——后端起来了吗？演示数据开了吗（app.demo.enabled=true）？');
    process.exit(1);
  }
}

// ---- 3. 握手 ----
const init = await rpc('initialize', {
  protocolVersion: PROTOCOL_VERSION, capabilities: {}, clientInfo: { name: 'smoke', version: '1' },
}, 1);
check('带令牌 initialize 成功', init.status === 200, `HTTP ${init.status}`);
check('握手返回会话ID', Boolean(sessionId), String(sessionId));
check('服务端自报名（serverInfo.name = flyfish-prd）',
  init.json?.result?.serverInfo?.name === 'flyfish-prd', JSON.stringify(init.json?.result?.serverInfo));
if (init.status !== 200) { console.log('\n握手失败，后续无法继续。'); process.exit(1); }

await rpc('notifications/initialized', undefined, undefined);

// ---- 4. 工具清单 ----
const tools = await rpc('tools/list', {}, 2);
const toolList = tools.json?.result?.tools ?? [];
const names = toolList.map((t) => t.name);
const byName = new Map(toolList.map((t) => [t.name, t]));

check(`21 个工具都在（13 只读含 whoami + 8 新建）`,
  toolList.length === 21 && [...READ_TOOLS, ...CREATE_TOOLS].every((n) => names.includes(n)),
  `count=${toolList.length} names=${JSON.stringify(names)}`);

check('13 个只读工具（含 whoami）都标成只读（readOnlyHint=true，否则 AI 客户端会以为有破坏性）',
  READ_TOOLS.every((n) => byName.get(n)?.annotations?.readOnlyHint === true),
  JSON.stringify(READ_TOOLS.map((n) => [n, byName.get(n)?.annotations])));

// 本轮核心：写工具的标注是**事实描述**——它写库（readOnlyHint=false），
// 但只新建、不改既有数据（destructiveHint=false）。这条是「只开放新建」这个口径的护栏。
check('8 个 create_* 都标成非只读（readOnlyHint=false）',
  CREATE_TOOLS.every((n) => byName.get(n)?.annotations?.readOnlyHint === false),
  JSON.stringify(CREATE_TOOLS.map((n) => [n, byName.get(n)?.annotations?.readOnlyHint])));

check('8 个 create_* 都标成非破坏性（destructiveHint=false：只新建，不毁既有数据）',
  CREATE_TOOLS.every((n) => byName.get(n)?.annotations?.destructiveHint === false),
  JSON.stringify(CREATE_TOOLS.map((n) => [n, byName.get(n)?.annotations?.destructiveHint])));

// ---- 5. 调读工具 ----
const mine = await rpc('tools/call', { name: 'list_my_scenarios', arguments: {} }, 3);
check('list_my_scenarios 调用成功且不是错误结果',
  mine.json?.result?.isError === false, JSON.stringify(mine.json?.result)?.slice(0, 200));

const text = mine.json?.result?.content?.[0]?.text ?? '';
check('结果里能读到 demo_shop 的演示剧本（迷雾灯塔）', text.includes('迷雾灯塔'), text.slice(0, 200));

const shelvable = await rpc('tools/call', { name: 'list_shelvable_scenarios', arguments: {} }, 4);
const shelfText = shelvable.json?.result?.content?.[0]?.text ?? '';
check('list_shelvable_scenarios 返回带来源标记（OWN / SHARED）',
  shelfText.includes('"source"'), shelfText.slice(0, 200));

const whoami = await rpc('tools/call', { name: 'whoami', arguments: {} }, 41);
const whoamiText = whoami.json?.result?.content?.[0]?.text ?? '';
check('whoami 返回当前授权账号（userId / nickname / userType）',
  whoami.json?.result?.isError === false
    && whoamiText.includes('"userId"') && whoamiText.includes('"nickname"') && whoamiText.includes('"userType"'),
  whoamiText.slice(0, 200));

// ---- 6. 真建一个剧本（名字带时间戳，避免撞库 / 避免和上一轮混） ----
const stamp = new Date().toISOString().replace(/[-:.TZ]/g, '').slice(0, 17);
const scenarioName = `冒烟剧本 ${stamp}`;

const created = await rpc('tools/call', {
  name: 'create_scenario',
  // ⚠️ 参数包在 input 里（见文件头）
  arguments: { input: { scenarioName } },
}, 5);
const createdResult = created.json?.result;
const scenarioView = toolJson(createdResult);
check('create_scenario 建成功（isError=false）',
  createdResult?.isError === false, JSON.stringify(createdResult)?.slice(0, 300));
check('create_scenario 返回里含刚提交的剧本名',
  JSON.stringify(scenarioView ?? '').includes(scenarioName), JSON.stringify(scenarioView)?.slice(0, 300));

const scenarioId = scenarioView?.scenarioId;
check('create_scenario 返回了 scenarioId', typeof scenarioId === 'string' && scenarioId.length > 0,
  JSON.stringify(scenarioView)?.slice(0, 300));

// ---- 7. 用拿到的 scenarioId 建章节（证明这个 id 真的可用，不只是看着像） ----
if (scenarioId) {
  const chapter = await rpc('tools/call', {
    name: 'create_scenario_chapter',
    arguments: { input: { scenarioId, chapterNo: 1, chapterName: '冒烟第一章' } },
  }, 6);
  check('create_scenario_chapter 建成功（isError=false）',
    chapter.json?.result?.isError === false, JSON.stringify(chapter.json?.result)?.slice(0, 300));
}

// ---- 8. 写入对读口可见：list_my_scenarios 要能读回刚建的那个剧本 ----
const afterCreate = await rpc('tools/call', { name: 'list_my_scenarios', arguments: {} }, 7);
check('list_my_scenarios 读得到刚用 MCP 建出来的剧本（写入对读口可见）',
  (afterCreate.json?.result?.content?.[0]?.text ?? '').includes(scenarioName),
  (afterCreate.json?.result?.content?.[0]?.text ?? '').slice(0, 300));

console.log(`\n结果：${pass} 通过 / ${fail} 失败`);
process.exit(fail === 0 ? 0 : 1);
