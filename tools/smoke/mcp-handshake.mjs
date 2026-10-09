/**
 * MCP 适配层冒烟验证：手写 Streamable-HTTP 的 JSON-RPC 调用，**不依赖任何 MCP 客户端 SDK**。
 *
 * 用法（先按 docs/部署与启动.md 把后端起起来，并带 app.demo.enabled=true）：
 *
 *   node tools/smoke/mcp-handshake.mjs
 *   BASE=http://localhost:9090 node tools/smoke/mcp-handshake.mjs
 *
 * 退出码 0 表示全过。它盯两件事：**匿名必须进不来**，以及带令牌时工具能列能调。
 */
const base = process.env.BASE ?? 'http://localhost:8080';
const endpoint = base + '/mcp';
const PROTOCOL_VERSION = '2025-06-18';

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
  return { status: res.status, sessionId: sid, contentType, json, text };
}

console.log(`目标：${endpoint}`);

// ---- 1. 匿名必须被挡 ----
const anon = await rpc('initialize', {
  protocolVersion: PROTOCOL_VERSION, capabilities: {}, clientInfo: { name: 'smoke', version: '1' },
}, 0, null);
check('匿名 initialize 被拒 = 401（MCP starter 自己不鉴权，靠 SecurityConfig 兜）',
  anon.status === 401, `HTTP ${anon.status}`);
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
check('三个只读工具都在', ['list_my_scenarios', 'list_scenario_chapters', 'list_shelvable_scenarios']
  .every((n) => names.includes(n)), JSON.stringify(names));
check('工具被标成只读（readOnlyHint=true，否则 AI 客户端会以为有破坏性）',
  toolList.length > 0 && toolList.every((t) => t.annotations?.readOnlyHint === true),
  JSON.stringify(toolList.map((t) => [t.name, t.annotations?.readOnlyHint, t.annotations?.destructiveHint])));

// ---- 5. 调工具 ----
const mine = await rpc('tools/call', { name: 'list_my_scenarios', arguments: {} }, 3);
check('list_my_scenarios 调用成功且不是错误结果',
  mine.json?.result?.isError === false, JSON.stringify(mine.json?.result)?.slice(0, 200));

const text = mine.json?.result?.content?.[0]?.text ?? '';
check('结果里能读到 demo_shop 的演示剧本（迷雾灯塔）', text.includes('迷雾灯塔'), text.slice(0, 200));

const shelvable = await rpc('tools/call', { name: 'list_shelvable_scenarios', arguments: {} }, 4);
const shelfText = shelvable.json?.result?.content?.[0]?.text ?? '';
check('list_shelvable_scenarios 返回带来源标记（OWN / SHARED）',
  shelfText.includes('"source"'), shelfText.slice(0, 200));

console.log(`\n结果：${pass} 通过 / ${fail} 失败`);
process.exit(fail === 0 ? 0 : 1);
