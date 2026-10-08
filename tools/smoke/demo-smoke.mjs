/**
 * 演示环境的冒烟验证：把体验页会调的接口按顺序走一遍。
 *
 * 用法（先按 docs/部署与启动.md 把后端起起来，并带 `app.demo.enabled=true`）：
 *
 *   node tools/smoke/demo-smoke.mjs
 *   BASE=http://localhost:9090 node tools/smoke/demo-smoke.mjs     # 换端口
 *
 * 它**可重复执行**：每次用的账号名带随机后缀，不会因为"上次已经建过"而失败。
 *
 * ⚠️ 它验的是**接口**，不是页面的点击与渲染——那部分验不了。
 *    页面脚本的语法另用 `node --check` 验（见 docs/部署与启动.md 第 6 节）。
 */
const base = process.env.BASE ?? 'http://localhost:8080';
const suffix = Math.random().toString(36).slice(2, 8);

let pass = 0, fail = 0;
function check(name, cond, detail = '') {
  if (cond) { pass++; console.log(`  ok    ${name}`); }
  else { fail++; console.log(`  FAIL  ${name}  ${detail}`); }
}

async function call(method, path, body, token) {
  const res = await fetch(base + path, {
    method,
    headers: { 'Content-Type': 'application/json', ...(token ? { Authorization: `Bearer ${token}` } : {}) },
    body: body ? JSON.stringify(body) : undefined,
  });
  let json = null;
  try { json = await res.json(); } catch { /* 非 JSON 响应 */ }
  return { status: res.status, json };
}

async function login(loginName, password) {
  const r = await call('POST', '/api/auth/login', { loginName, password });
  return { status: r.status, userType: r.json?.data?.userType, userId: r.json?.data?.userId, token: r.json?.data?.token };
}

console.log(`目标：${base}`);
console.log('— 身份 —');
const shop = await login('demo_shop', 'Demo12345');
check('演示店家能登录', shop.status === 200 && shop.userType === 'SHOP', JSON.stringify(shop));
const player = await login('demo_player', 'Demo12345');
check('演示玩家能登录', player.status === 200 && player.userType === 'PLAYER', JSON.stringify(player));
const admin = await login('admin', 'Admin12345');
check('管理员能登录', admin.status === 200 && admin.userType === 'ADMIN', JSON.stringify(admin));
if (!shop.token) {
  console.log('\n店家登录失败——后端起来了吗？演示数据开了吗（app.demo.enabled=true）？');
  process.exit(1);
}

console.log('— 演示数据 —');
const mine = await call('GET', '/api/scenarios/mine', null, shop.token);
const scenarios = mine.json?.data ?? [];
const lighthouse = scenarios.find((s) => s.scenarioName === '迷雾灯塔');
const draft = scenarios.find((s) => s.scenarioName === '半成品剧本（草稿）');
check('演示剧本「迷雾灯塔」存在且已发布', lighthouse?.status === 'PUBLISHED', JSON.stringify(mine.json));

const chapters = lighthouse
  ? await call('GET', `/api/scenarios/${lighthouse.scenarioId}/chapters`, null, shop.token) : { json: null };
check('「迷雾灯塔」有三个章节', chapters.json?.data?.length === 3, String(chapters.json?.data?.length));

const shelves = await call('GET', '/api/bookshelves/mine', null, shop.token);
const shelf = shelves.json?.data?.find((b) => b.bookshelfName === '本店招牌本');
check('演示书架「本店招牌本」存在且启用', shelf?.status === 'ENABLED', JSON.stringify(shelves.json));

if (!draft || !shelf || !lighthouse) {
  console.log('\n演示数据不完整——请用 app.demo.enabled=true 重启，或删掉 backend/data 重建。');
  process.exit(1);
}

const shelvable = await call('GET', '/api/shelvable-scenarios', null, shop.token);
const ids = (shelvable.json?.data ?? []).map((s) => s.scenarioId);
check('可上架列表含「迷雾灯塔」', ids.includes(lighthouse.scenarioId));
check('可上架列表不含草稿（校验第 15 条）', !ids.includes(draft.scenarioId));

console.log('— 内容链：建 → 加章 → 发布 → 上架 —');
const created = await call('POST', '/api/scenarios',
  { scenarioName: `冒烟剧本 ${suffix}`, scenarioSummary: '由 demo-smoke 创建，可删' }, shop.token);
check('店家能建剧本', created.status === 200 && created.json.data.status === 'DRAFT', JSON.stringify(created.json));
const sid = created.json?.data?.scenarioId;

const chapter = await call('POST', `/api/scenarios/${sid}/chapters`,
  { chapterNo: 1, chapterName: '第一章', chapterContent: '正文' }, shop.token);
check('能加章节', chapter.status === 200, JSON.stringify(chapter.json));

const tooEarly = await call('POST', `/api/bookshelves/${shelf.bookshelfId}/scenarios`,
  { scenarioId: sid }, shop.token);
check('草稿上架被拒 = 40903（校验第 15 条）',
  tooEarly.status === 409 && tooEarly.json?.code === 40903, `${tooEarly.status} ${JSON.stringify(tooEarly.json)}`);

const published = await call('POST', `/api/scenarios/${sid}/publish`, null, shop.token);
check('剧本能发布', published.status === 200 && published.json.data.status === 'PUBLISHED');

const shelved = await call('POST', `/api/bookshelves/${shelf.bookshelfId}/scenarios`,
  { scenarioId: sid }, shop.token);
check('发布后能上架', shelved.status === 200 && shelved.json.data.status === 'SHELVED', JSON.stringify(shelved.json));

console.log('— 权限差异 —');
const playerCreate = await call('POST', '/api/scenarios', { scenarioName: '玩家想建的' }, player.token);
check('玩家建剧本被拒 = 40300（校验第 16 条）',
  playerCreate.status === 403 && playerCreate.json?.code === 40300, `${playerCreate.status} ${JSON.stringify(playerCreate.json)}`);

const shop2LoginName = `demo_shop2_${suffix}`;
const newShop = await call('POST', '/api/admin/shops',
  { loginName: shop2LoginName, password: 'Shop12345', nickname: `第二家店 ${suffix}` }, admin.token);
check('管理员能建店家账号', newShop.status === 200 && newShop.json.data.userType === 'SHOP', JSON.stringify(newShop.json));

console.log('— 分享与授权 —');
const shop2 = newShop.json?.data?.userId;
if (shop2) {
  const share = await call('POST', `/api/scenarios/${sid}/shares`, { toUserId: shop2 }, shop.token);
  check('作者能分享剧本', share.status === 200 && share.json.data.status === 'ACTIVE', JSON.stringify(share.json));

  const shop2Session = await login(shop2LoginName, 'Shop12345');
  const shop2Shelvable = await call('GET', '/api/shelvable-scenarios', null, shop2Session.token);
  const shared = (shop2Shelvable.json?.data ?? []).find((s) => s.scenarioId === sid);
  check('第二家店的可上架列表里出现 SHARED（校验第 3 条）',
    shared?.source === 'SHARED', JSON.stringify(shop2Shelvable.json?.data));
}

console.log(`\n结果：${pass} 通过 / ${fail} 失败`);
process.exit(fail === 0 ? 0 : 1);
