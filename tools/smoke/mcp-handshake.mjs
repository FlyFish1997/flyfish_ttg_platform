/**
 * MCP 适配层冒烟验证：手写 Streamable-HTTP 的 JSON-RPC 调用，**不依赖任何 MCP 客户端 SDK**。
 *
 * 用法（先按 docs/部署与启动.md 把后端起起来，并带 app.demo.enabled=true）：
 *
 *   node tools/smoke/mcp-handshake.mjs
 *   BASE=http://localhost:9090 node tools/smoke/mcp-handshake.mjs
 *
 * 退出码 0 表示全过。它盯四件事：**匿名必须进不来、且 401 要带 `WWW-Authenticate`**、
 * 带令牌时工具能列能调（163 个工具、标注真实），以及**写工具真的能改出东西、且能被读口读回来**。
 *
 * ## 入参形状
 *
 * 收**一个**专用 record 的工具（全部 create_* / update_* / 带嵌套数组的 upsert 等），
 * `arguments` 必须是 `{"input": {...}}`；纯标量参数的工具（list_ 与 get_ 开头、动作类）是扁平的。
 * 看 `tools/list` 的 `inputSchema.required` 即可分辨。写成错误形状会被客户端侧 schema 校验当场拒。
 */
const base = process.env.BASE ?? 'http://localhost:8080';
const endpoint = base + '/mcp';
const PROTOCOL_VERSION = '2025-06-18';

/** 2026-12-19 口径：内容创作 + 定义与价格两个菜单下店家可操作的全部功能。 */
const TOTAL_TOOLS = 163;
const READ_ONLY_TOOLS = 57;
const CREATE_TOOLS = [
  'create_scenario', 'create_scenario_chapter', 'create_map', 'create_building',
  'create_npc_character', 'create_item', 'create_skill', 'create_talent', 'create_persona',
];
const SPOT_TOOLS = [
  'update_scenario', 'update_npc_character', 'update_item', 'update_skill', 'update_talent',
  'update_buff', 'set_shop_price', 'publish_scenario', 'transfer_scenario', 'upload_image',
  'save_scenario_forbidden', 'get_scenario_worldview', 'list_shop_prices', 'delete_map',
  'place_map_building', 'grant_skill_to_players', 'list_pricing_shops', 'whoami',
  'list_personas', 'get_persona', 'update_persona', 'delete_persona', 'enable_persona', 'disable_persona',
];

let token = process.env.TOKEN ?? null;
let sessionId = null;
let pass = 0;
let fail = 0;
let seq = 10;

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

async function call(name, args = {}) {
  const r = await rpc('tools/call', { name, arguments: args }, ++seq);
  return r.json?.result ?? {};
}

/** 调工具并断言不是错误结果；返回解析后的 JSON（对象或数组）。 */
async function ok(name, args, label) {
  const result = await call(name, args);
  const okFlag = result.isError === false;
  check(label ?? `${name} 成功`, okFlag, JSON.stringify(result).slice(0, 320));
  return toolJson(result);
}

const input = (body) => ({ input: body });

console.log(`目标：${endpoint}`);

// ---- 1. 匿名必须被挡 ----
const anon = await rpc('initialize', {
  protocolVersion: PROTOCOL_VERSION, capabilities: {}, clientInfo: { name: 'smoke', version: '1' },
}, 0, null);
check('匿名 initialize 被拒 = 401（MCP starter 自己不鉴权，靠 SecurityConfig 兜）',
  anon.status === 401, `HTTP ${anon.status}`);
check('匿名 401 带 WWW-Authenticate 且指向受保护资源元数据（MCP MUST #3）',
  (anon.headers.get('www-authenticate') || '').includes('resource_metadata='),
  `WWW-Authenticate=${anon.headers.get('www-authenticate')}`);
sessionId = null;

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
check('服务端自报名（serverInfo.name = flyfish-ttg-platform）',
  init.json?.result?.serverInfo?.name === 'flyfish-ttg-platform', JSON.stringify(init.json?.result?.serverInfo));
if (init.status !== 200) { console.log('\n握手失败，后续无法继续。'); process.exit(1); }

await rpc('notifications/initialized', undefined, undefined);

// ---- 4. 工具清单与标注 ----
const tools = await rpc('tools/list', {}, 2);
const toolList = tools.json?.result?.tools ?? [];
const names = toolList.map((t) => t.name);
const byName = new Map(toolList.map((t) => [t.name, t]));
const readOnly = toolList.filter((t) => t.annotations?.readOnlyHint === true);
const writable = toolList.filter((t) => t.annotations?.readOnlyHint === false);
const destructive = toolList.filter((t) => t.annotations?.destructiveHint === true);

check(`共 ${TOTAL_TOOLS} 个工具，且关键新工具都在`,
  toolList.length === TOTAL_TOOLS && SPOT_TOOLS.every((n) => names.includes(n)),
  `count=${toolList.length} missingSpot=${JSON.stringify(SPOT_TOOLS.filter((n) => !names.includes(n)))}`);
check(`只读工具 ${READ_ONLY_TOOLS} 个且全部 readOnlyHint=true、destructiveHint=false`,
  readOnly.length === READ_ONLY_TOOLS && readOnly.every((t) => t.annotations?.destructiveHint === false),
  `readOnly=${readOnly.length}`);
check('其余 101 个写工具 readOnlyHint=false（写库不谎称只读）',
  writable.length === TOTAL_TOOLS - READ_ONLY_TOOLS,
  `writable=${writable.length}`);
check('8 个 create_* 标成非破坏性（destructiveHint=false，只新建）',
  CREATE_TOOLS.every((n) => byName.get(n)?.annotations?.readOnlyHint === false
    && byName.get(n)?.annotations?.destructiveHint === false),
  JSON.stringify(CREATE_TOOLS.map((n) => [n, byName.get(n)?.annotations])));
check('会改动既有记录的工具如实标 destructiveHint=true（含 update_*/disable_*/delete_*/revoke_*）',
  ['update_scenario', 'update_npc_character', 'update_item', 'update_skill', 'update_talent', 'update_buff',
    'disable_item', 'delete_map', 'delete_building', 'revoke_npc_share', 'set_shop_price', 'save_scenario_forbidden']
    .every((n) => byName.get(n)?.annotations?.destructiveHint === true),
  JSON.stringify(destructive.length));
check('每个工具都带 inputSchema（客户端可据此组参数）',
  toolList.every((t) => t.inputSchema && typeof t.inputSchema === 'object'));

// ---- 5. 身份与既有只读 ----
const whoami = await ok('whoami', {});
check('whoami 返回当前授权账号（userId / nickname / userType）',
  Boolean(whoami?.userId) && Boolean(whoami?.userType), JSON.stringify(whoami));
const mine = await ok('list_my_scenarios', {});
check('list_my_scenarios 读到 demo_shop 的演示剧本（迷雾灯塔）',
  JSON.stringify(mine ?? '').includes('迷雾灯塔'), JSON.stringify(mine)?.slice(0, 200));
const shelfable = await ok('list_shelvable_scenarios', {});
check('list_shelvable_scenarios 返回带来源标记（source）',
  JSON.stringify(shelfable ?? '').includes('"source"'), JSON.stringify(shelfable)?.slice(0, 200));

// ---- 6. 内容创作：剧本 / 章节 / 世界观 / 书架 ----
const stamp = new Date().toISOString().replace(/[-:.TZ]/g, '').slice(0, 17);
const sfx = stamp + '-' + Math.floor(Math.random() * 1000);

const wv = await ok('create_worldview', input({ worldviewTitle: `冒烟世界观 ${sfx}`, worldviewContent: '初稿' }));
const wvId = wv?.worldviewId;
if (wvId) {
  const wv2 = await ok('update_worldview', input({ worldviewId: wvId, worldviewTitle: `冒烟世界观改 ${sfx}`, worldviewContent: '二稿' }));
  check('update_worldview 真的改了标题与正文', wv2?.worldviewContent === '二稿', JSON.stringify(wv2));
  check('get_worldview 读回改名结果', (await ok('get_worldview', { worldviewId: wvId }))?.worldviewTitle === `冒烟世界观改 ${sfx}`);
  check('list_my_worldviews 含新建世界观', JSON.stringify(await ok('list_my_worldviews', {}) ?? '').includes(wvId));
  check('disable_worldview → DISABLED', (await ok('disable_worldview', { worldviewId: wvId }))?.status === 'DISABLED');
  check('enable_worldview → ENABLED', (await ok('enable_worldview', { worldviewId: wvId }))?.status === 'ENABLED');
  check('list_worldview_shares 可读', Array.isArray(await ok('list_worldview_shares', { worldviewId: wvId })));
  check('list_shared_worldviews 可读', Array.isArray(await ok('list_shared_worldviews', {})));
  check('list_attachable_worldviews 含新建世界观', JSON.stringify(await ok('list_attachable_worldviews', {}) ?? '').includes(wvId));
}

const scenario = await ok('create_scenario', input({ scenarioName: `冒烟剧本 ${sfx}`, worldviewId: wvId ?? undefined }));
const scenarioId = scenario?.scenarioId;
check('create_scenario 返回 scenarioId', typeof scenarioId === 'string' && scenarioId.length > 0, JSON.stringify(scenario));

if (scenarioId) {
  const upd = await ok('update_scenario', input({ scenarioId, scenarioName: `冒烟剧本改 ${sfx}`, scenarioSummary: '冒烟简介' }));
  check('update_scenario 真的改名', upd?.scenarioName === `冒烟剧本改 ${sfx}` && upd?.scenarioSummary === '冒烟简介', JSON.stringify(upd));
  check('get_scenario 读回改名', (await ok('get_scenario', { scenarioId }))?.scenarioName === `冒烟剧本改 ${sfx}`);
  const sv = await ok('get_scenario_worldview', { scenarioId });
  check('get_scenario_worldview 返回挂载状态', sv && 'source' in sv, JSON.stringify(sv));
  await ok('set_scenario_worldview', { scenarioId, worldviewId: null });
  check('set_scenario_worldview(null) 解挂 → source=NONE', (await ok('get_scenario_worldview', { scenarioId }))?.source === 'NONE');
  await ok('set_scenario_worldview', { scenarioId, worldviewId: wvId ?? '' });
  check('set_scenario_worldview(id) 重新挂上', (await ok('get_scenario_worldview', { scenarioId }))?.worldviewId === wvId);

  // 禁用清单：需要自己建的候选定义
  const fTalent = await ok('create_talent', input({ talentName: `冒烟禁天赋 ${sfx}` }));
  const fSkill = await ok('create_skill', input({ skillName: `冒烟禁技能 ${sfx}`, skillType: 'ACTIVE', costs: [{ costType: 'PROFESSION', costAmount: 1 }] }));
  const fItem = await ok('create_item', input({ itemName: `冒烟禁物品 ${sfx}`, itemType: 'OTHER', volume: 1 }));
  if (fTalent && fSkill && fItem) {
    const cands = await ok('list_scenario_forbidden_candidates', { scenarioId, forbiddenType: 'TALENT' });
    check('list_scenario_forbidden_candidates 含自建天赋', JSON.stringify(cands ?? '').includes(fTalent.talentId));
    await ok('save_scenario_forbidden', input({ scenarioId, talentIds: [fTalent.talentId], skillIds: [fSkill.skillId], itemIds: [fItem.itemId] }));
    const forbidden = await ok('get_scenario_forbidden', { scenarioId });
    check('save_scenario_forbidden 后 get_scenario_forbidden 三份清单都在', JSON.stringify(forbidden ?? '').includes(fTalent.talentId)
      && JSON.stringify(forbidden ?? '').includes(fSkill.skillId) && JSON.stringify(forbidden ?? '').includes(fItem.itemId));
  }
  check('list_scenario_shares 可读', Array.isArray(await ok('list_scenario_shares', { scenarioId })));
  check('list_shares_to_me 可读', Array.isArray(await ok('list_shares_to_me', {})));

  // 章节：剧本内章节 + 独立章节
  const chapter = await ok('create_scenario_chapter', input({ scenarioId, chapterNo: 1, chapterName: '冒烟第一章' }));
  const chapterId = chapter?.chapterId;
  if (chapterId) {
    check('get_chapter 读回正文', (await ok('get_chapter', { chapterId }))?.chapterId === chapterId);
    check('update_chapter 改名生效', (await ok('update_chapter', input({ chapterId, chapterName: '冒烟第一章改' })))?.chapterName === '冒烟第一章改');
    check('publish_chapter → PUBLISHED', (await ok('publish_chapter', { chapterId }))?.status === 'PUBLISHED');
    check('unpublish_chapter → DRAFT', (await ok('unpublish_chapter', { chapterId }))?.status === 'DRAFT');
    check('publish_chapter 再发布（供剧本发布）', (await ok('publish_chapter', { chapterId }))?.status === 'PUBLISHED');
  }
  const standalone = await ok('create_standalone_chapter', input({ chapterName: `冒烟独立章 ${sfx}` }));
  const standaloneId = standalone?.chapterId;
  if (standaloneId) {
    check('list_my_standalone_chapters 含独立章', JSON.stringify(await ok('list_my_standalone_chapters', {}) ?? '').includes(standaloneId));
    check('attach_chapter 挂到剧本', (await ok('attach_chapter', input({ chapterId: standaloneId, scenarioId, chapterNo: 2 })))?.scenarioId === scenarioId);
    check('detach_chapter 摘成独立章', (await ok('detach_chapter', { chapterId: standaloneId }))?.scenarioId == null);
  }

  // 剧本状态机
  check('publish_scenario → PUBLISHED', (await ok('publish_scenario', { scenarioId }))?.status === 'PUBLISHED');
  check('unpublish_scenario → DRAFT', (await ok('unpublish_scenario', { scenarioId }))?.status === 'DRAFT');
  await ok('publish_scenario', { scenarioId });
  check('archive_scenario → ARCHIVED', (await ok('archive_scenario', { scenarioId }))?.status === 'ARCHIVED');
  check('unarchive_scenario → PUBLISHED', (await ok('unarchive_scenario', { scenarioId }))?.status === 'PUBLISHED');

  // 书架
  const bookshelf = await ok('create_bookshelf', { bookshelfName: `冒烟书架 ${sfx}` });
  const bookshelfId = bookshelf?.bookshelfId;
  if (bookshelfId) {
    check('list_my_bookshelves 含新书架', JSON.stringify(await ok('list_my_bookshelves', {}) ?? '').includes(bookshelfId));
    check('update_bookshelf 改名生效', (await ok('update_bookshelf', { bookshelfId, bookshelfName: `冒烟书架改 ${sfx}` }))?.bookshelfName === `冒烟书架改 ${sfx}`);
    check('shelve_scenario 上架已发布剧本', (await ok('shelve_scenario', { bookshelfId, scenarioId }))?.scenarioId === scenarioId);
    check('get_bookshelf 详情含上架剧本', JSON.stringify(await ok('get_bookshelf', { bookshelfId }) ?? '').includes(scenarioId));
    await ok('delist_scenario', { bookshelfId, scenarioId });
    check('disable_bookshelf → DISABLED', (await ok('disable_bookshelf', { bookshelfId }))?.status === 'DISABLED');
    check('enable_bookshelf → ENABLED', (await ok('enable_bookshelf', { bookshelfId }))?.status === 'ENABLED');
  }
}

// ---- 7. 定义与价格：物品 / 技能 / 天赋 / 增减益 / 定价 / 上传 ----
const item = await ok('create_item', input({ itemName: `冒烟物品 ${sfx}`, itemType: 'OTHER', volume: 1 }));
const itemId = item?.itemId;
if (itemId) {
  check('get_item 读回物品', (await ok('get_item', { itemId }))?.itemName === `冒烟物品 ${sfx}`);
  const iu = await ok('update_item', input({ itemId, itemName: `冒烟物品改 ${sfx}`, itemType: 'OTHER', volume: 2, itemDesc: '冒烟说明' }));
  check('update_item（整体替换）生效', iu?.itemName === `冒烟物品改 ${sfx}` && iu?.volume === 2 && iu?.itemDesc === '冒烟说明', JSON.stringify(iu));
  check('disable_item → DISABLED', (await ok('disable_item', { itemId }))?.status === 'DISABLED');
  check('toggle disabled list includes item', JSON.stringify(await ok('list_items', { status: 'DISABLED' }) ?? '').includes(itemId));
  check('enable_item → ENABLED', (await ok('enable_item', { itemId }))?.status === 'ENABLED');
}
const gold = await ok('create_item', input({ itemName: `冒烟金币 ${sfx}`, itemType: 'CURRENCY', volume: 0, stackable: 1, isCurrency: 1 }));
const goldId = gold?.itemId;

const skill = await ok('create_skill', input({
  skillName: `冒烟技能 ${sfx}`, skillType: 'ACTIVE', damageValue: 5,
  costs: [{ costType: 'PROFESSION', costAmount: 1 }], rangeType: 'SINGLE', cooldownRounds: 1,
}));
const skillId = skill?.skillId;
if (skillId) {
  check('create_skill 写入 rangeType/cooldownRounds', skill?.rangeType === 'SINGLE' && skill?.cooldownRounds === 1, JSON.stringify(skill));
  const su = await ok('update_skill', input({
    skillId, skillName: `冒烟技能改 ${sfx}`, skillType: 'ACTIVE', damageValue: 8, skillDesc: '改后说明',
    costs: [{ costType: 'PROFESSION', costAmount: 1 }], useRange: 1, effectRange: 0, iconUrl: '',
    effects: [], buffs: [], rangeType: 'SINGLE', cooldownRounds: 2,
  }));
  check('update_skill（整体替换）改名并改冷却', su?.skillName === `冒烟技能改 ${sfx}` && su?.cooldownRounds === 2, JSON.stringify(su));
  check('get_skill 读回技能', (await ok('get_skill', { skillId }))?.skillName === `冒烟技能改 ${sfx}`);
  check('list_skills 含新技能', JSON.stringify(await ok('list_skills', {}) ?? '').includes(skillId));
  if (goldId) {
    check('set_skill_price 写入 100', (await ok('set_skill_price', input({ skillId, currencyItemId: goldId, price: 100 })))?.price === 100);
    check('list_skill_prices 含货币行', JSON.stringify(await ok('list_skill_prices', { skillId }) ?? '').includes(goldId));
    check('disable_skill_price → DISABLED', (await ok('disable_skill_price', { skillId, currencyItemId: goldId }))?.status === 'DISABLED');
    check('enable_skill_price → ENABLED', (await ok('enable_skill_price', { skillId, currencyItemId: goldId }))?.status === 'ENABLED');
  }
  check('disable_skill → DISABLED', (await ok('disable_skill', { skillId }))?.status === 'DISABLED');
  check('list_skills(DISABLED) 含停用项', JSON.stringify(await ok('list_skills', { status: 'DISABLED' }) ?? '').includes(skillId));
  check('enable_skill → ENABLED', (await ok('enable_skill', { skillId }))?.status === 'ENABLED');
  check('list_shop_players 可读（发放弹窗名单）', Array.isArray(await ok('list_shop_players', {})));
}

const talent = await ok('create_talent', input({ talentName: `冒烟天赋 ${sfx}` }));
const talentId = talent?.talentId;
if (talentId) {
  const tu = await ok('update_talent', input({ talentId, talentName: `冒烟天赋改 ${sfx}`, talentDesc: '改后说明', effectDesc: '效果', firstStrike: 0, iconUrl: '', effects: [] }));
  check('update_talent（整体替换）生效', tu?.talentName === `冒烟天赋改 ${sfx}` && tu?.talentDesc === '改后说明', JSON.stringify(tu));
  check('get_talent 读回天赋', (await ok('get_talent', { talentId }))?.talentDesc === '改后说明');
  if (goldId) {
    check('set_talent_price 写入 200', (await ok('set_talent_price', input({ talentId, currencyItemId: goldId, price: 200 })))?.price === 200);
    check('list_talent_prices 含货币行', JSON.stringify(await ok('list_talent_prices', { talentId }) ?? '').includes(goldId));
    check('disable_talent_price → DISABLED', (await ok('disable_talent_price', { talentId, currencyItemId: goldId }))?.status === 'DISABLED');
    check('enable_talent_price → ENABLED', (await ok('enable_talent_price', { talentId, currencyItemId: goldId }))?.status === 'ENABLED');
  }
  check('disable_talent → DISABLED', (await ok('disable_talent', { talentId }))?.status === 'DISABLED');
  check('enable_talent → ENABLED', (await ok('enable_talent', { talentId }))?.status === 'ENABLED');
}

const buff = await ok('create_buff', input({
  buffName: `冒烟增减益 ${sfx}`, buffCategory: 'BUFF', durationRounds: 2,
  effects: [{ effectTarget: 'ATTR', attrCode: 'STRENGTH', effectValue: 3 }],
}));
const buffId = buff?.buffId;
if (buffId) {
  check('get_buff 读回增减益', (await ok('get_buff', { buffId }))?.buffName === `冒烟增减益 ${sfx}`);
  check('list_buffs 含新增减益', JSON.stringify(await ok('list_buffs', {}) ?? '').includes(buffId));
  const bu = await ok('update_buff', input({
    buffId, buffName: `冒烟增减益改 ${sfx}`, buffCategory: 'DEBUFF', durationRounds: 3, effectDesc: '改后效果',
    effects: [{ effectTarget: 'ATTR', attrCode: 'AGILITY', effectValue: -2 }],
  }));
  check('update_buff（整体替换）生效', bu?.buffName === `冒烟增减益改 ${sfx}` && bu?.buffCategory === 'DEBUFF', JSON.stringify(bu));
}

if (itemId && goldId) {
  const row = await ok('set_shop_price', input({ itemId, currencyItemId: goldId, price: 50 }));
  check('set_shop_price 写入 50', row?.price === 50, JSON.stringify(row));
  check('list_shop_prices 含刚写的价格行', JSON.stringify(await ok('list_shop_prices', {}) ?? '').includes(itemId));
}

const pngBase64 = 'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==';
const uploaded = await ok('upload_image', input({ fileName: 'mcp-smoke.png', contentBase64: pngBase64 }));
check('upload_image 返回 /api/assets/uploads/ 地址', String(uploaded?.url ?? '').startsWith('/api/assets/uploads/'), JSON.stringify(uploaded));

// ---- 8. NPC 角色卡：建 / 改 / 启停 / 人格 / 能力 / 复制（种族取演示数据第一条） ----
const races = await ok('list_races', {});
const raceId = Array.isArray(races) && races.length > 0 ? races[0].raceId : null;
check('list_races 返回可用 raceId（建卡依赖）', Boolean(raceId));
if (raceId) {
  const npc = await ok('create_npc_character', input({
    characterName: `冒烟NPC ${sfx}`, gender: 'M', raceId, level: 3,
    strength: 2, constitution: 4, spirit: 2, agility: 2, charm: 0,
  }));
  const npcId = npc?.characterId;
  if (npcId) {
    check('get_npc_character 读回新建 NPC', (await ok('get_npc_character', { characterId: npcId }))?.characterName === `冒烟NPC ${sfx}`);
    const nu = await ok('update_npc_character', input({ characterId: npcId, characterName: `冒烟NPC改 ${sfx}`, background: '冒烟背景', level: 4, strength: 3, constitution: 4, spirit: 2, agility: 3, charm: 0 }));
    check('update_npc_character 改名/改数值生效', nu?.characterName === `冒烟NPC改 ${sfx}` && nu?.level === 4 && nu?.strength === 3, JSON.stringify(nu));
    check('disable_npc_character → DISABLED', (await ok('disable_npc_character', { characterId: npcId }))?.status === 'DISABLED');
    check('enable_npc_character → ACTIVE', (await ok('enable_npc_character', { characterId: npcId }))?.status === 'ACTIVE');
    check('list_race_attrs 可读', Array.isArray(await ok('list_race_attrs', {})));
    const itemsView = await ok('get_npc_items', { characterId: npcId });
    check('get_npc_items 返回持有列表', itemsView && Array.isArray(itemsView.items), JSON.stringify(itemsView)?.slice(0, 160));
    await ok('get_npc_abilities', { characterId: npcId });
    await ok('get_character_effective_attrs', { characterId: npcId });
    const persona = `smoke-persona-${sfx}`;
    check('bind_npc_persona 绑定生效', (await ok('bind_npc_persona', { characterId: npcId, personaId: persona }))?.personaId === persona);
    check('get_npc_persona 读回绑定', (await ok('get_npc_persona', { characterId: npcId }))?.personaId === persona);
    await ok('bind_npc_persona', { characterId: npcId, personaId: '' });
    check('get_npc_persona 解绑后为空', (await ok('get_npc_persona', { characterId: npcId }))?.personaId == null);
    check('list_npc_shares 可读', Array.isArray(await ok('list_npc_shares', { characterId: npcId })));
    const copied = await ok('copy_npc_character', { characterId: npcId });
    check('copy_npc_character 生成新卡（卡主自复制）', typeof copied?.characterId === 'string' && copied.characterId !== npcId, JSON.stringify(copied)?.slice(0, 200));
    await ok('refresh_character_abilities', { characterId: npcId });

    // ---- 9. 地图与建筑 ----
    const mapScenario = await ok('create_scenario', input({ scenarioName: `冒烟地图剧本 ${sfx}` }));
    const mapScenarioId = mapScenario?.scenarioId;
    const mapChapter = mapScenarioId ? await ok('create_scenario_chapter', input({ scenarioId: mapScenarioId, chapterNo: 1, chapterName: '冒烟地图章' })) : null;
    const map = mapChapter ? await ok('create_map', input({ chapterId: mapChapter.chapterId, mapName: `冒烟地图 ${sfx}`, rowCount: 4, colCount: 4, mapType: 'OUTDOOR' })) : null;
    const mapId = map?.mapId;
    if (mapId) {
      check('get_map 读回地图', (await ok('get_map', { mapId }))?.mapName === `冒烟地图 ${sfx}`);
      check('update_map 改名/改类型生效', (await ok('update_map', input({ mapId, mapName: `冒烟地图改 ${sfx}`, mapType: 'INDOOR', effectDesc: '冒烟说明' })))?.mapType === 'INDOOR');
      const upsert = await ok('upsert_map_cells', input({ mapId, cells: [{ rowNo: 0, colNo: 0, cellType: 'GRASS', passable: 1, moveCost: 2, effectDesc: '冒烟格' }] }));
      check('upsert_map_cells updated=1', upsert?.updated === 1, JSON.stringify(upsert));
      const cells = await ok('list_map_cells', { mapId });
      const c00 = Array.isArray(cells) ? cells.find((c) => c.rowNo === 0 && c.colNo === 0) : null;
      check('list_map_cells 读回改过的格', c00?.moveCost === 2 && c00?.effectDesc === '冒烟格', JSON.stringify(c00));
      check('list_cell_type_stamina 可读', Array.isArray(await ok('list_cell_type_stamina', {})));
      check('list_map_characters 可读', Array.isArray(await ok('list_map_characters', { mapId })));

      if (buffId && c00?.mapCellId) {
        const attached = await ok('attach_map_cell_buff', input({ mapId, mapCellId: c00.mapCellId, buffId, durationRounds: 3 }));
        check('attach_map_cell_buff 挂靠生效', attached?.buffId === buffId && attached?.durationRounds === 3, JSON.stringify(attached));
        check('list_map_cell_buffs 含挂靠', JSON.stringify(await ok('list_map_cell_buffs', { mapId }) ?? '').includes(buffId));
        await ok('remove_map_cell_buff', { mapId, mapCellId: c00.mapCellId, buffId });
        check('remove_map_cell_buff 后列表不含', !JSON.stringify(await ok('list_map_cell_buffs', { mapId }) ?? '').includes(buffId));
      }

      const bld = await ok('create_building', input({
        buildingName: `冒烟建筑 ${sfx}`, buildingDesc: '初始', destructible: 1,
        cells: [
          { rowNo: 0, colNo: 0, cellType: 'WATER', passable: 1, moveCost: 3, isEntrance: 1 },
          { rowNo: 0, colNo: 1, cellType: 'GRASS', passable: 1, moveCost: 1, isEntrance: 0 },
        ],
      }));
      const buildingId = bld?.buildingId;
      if (buildingId) {
        check('get_building 读回建筑', (await ok('get_building', { buildingId }))?.buildingName === `冒烟建筑 ${sfx}`);
        check('update_building 改名/描述生效', (await ok('update_building', input({ buildingId, buildingName: `冒烟建筑改 ${sfx}`, buildingDesc: '改后', destructible: 1 })))?.buildingName === `冒烟建筑改 ${sfx}`);
        check('disable_building → DISABLED', (await ok('disable_building', { buildingId }))?.status === 'DISABLED');
        check('enable_building → ENABLED', (await ok('enable_building', { buildingId }))?.status === 'ENABLED');
        check('list_building_shares 可读', Array.isArray(await ok('list_building_shares', { buildingId })));
        check('list_copyable_buildings 可读', Array.isArray(await ok('list_copyable_buildings', {})));
        const placed = await ok('place_map_building', input({ mapId, buildingId, originRow: 1, originCol: 1 }));
        const mapBuildingId = placed?.mapBuildingId;
        if (mapBuildingId) {
          check('list_map_buildings 含落位', JSON.stringify(await ok('list_map_buildings', { mapId }) ?? '').includes(mapBuildingId));
          const ruined = await ok('ruin_map_building_cell', input({ mapId, mapBuildingId, rowNo: 1, colNo: 1, passable: 1 }));
          check('ruin_map_building_cell → RUINS', JSON.stringify(ruined ?? '').includes('RUINS'), JSON.stringify(ruined)?.slice(0, 200));
          const restored = await ok('restore_map_building_cell', input({ mapId, mapBuildingId, rowNo: 1, colNo: 1 }));
          check('restore_map_building_cell 恢复非废墟', !JSON.stringify(restored ?? '').includes('RUINS'));
          check('destroy_map_building → DESTROYED', (await ok('destroy_map_building', { mapId, mapBuildingId }))?.status === 'DESTROYED');
          check('restore_map_building → INTACT', (await ok('restore_map_building', { mapId, mapBuildingId }))?.status === 'INTACT');
          check('remove_map_building → REMOVED', (await ok('remove_map_building', { mapId, mapBuildingId }))?.status === 'REMOVED');
        }
      }

      const fixed = await ok('create_npc_character', input({ characterName: `冒烟固定物 ${sfx}`, characterKind: 'FIXED_BUILDING' }));
      if (fixed?.characterId) {
        const fp = await ok('place_fixed_building', input({ mapId, characterId: fixed.characterId, rowNo: 3, colNo: 3 }));
        check('place_fixed_building 返回实例与地图', fp?.mapId === mapId && fp?.characterId !== fixed.characterId, JSON.stringify(fp)?.slice(0, 200));
      }
      await ok('place_character_on_map', input({ characterId: npcId, mapId, rowNo: 2, colNo: 2 }));
      check('list_map_characters 含刚放上的 NPC', JSON.stringify(await ok('list_map_characters', { mapId }) ?? '').includes(npcId));
      const left = await ok('leave_map', { characterId: npcId, mapId });
      check('leave_map 返回离场行', JSON.stringify(left ?? '').includes(npcId));
      check('离场后 list_map_characters 不再含该 NPC', !JSON.stringify(await ok('list_map_characters', { mapId }) ?? '').includes(npcId));
      const deleted = await ok('delete_map', { mapId });
      check('delete_map 返回 deleted=true', deleted?.deleted === true, JSON.stringify(deleted));
      check('list_my_maps 不再含已删地图', !JSON.stringify(await ok('list_my_maps', {}) ?? '').includes(mapId));
    }
  }
}

console.log(`\n结果：${pass} 通过 / ${fail} 失败`);
process.exit(fail === 0 ? 0 : 1);
