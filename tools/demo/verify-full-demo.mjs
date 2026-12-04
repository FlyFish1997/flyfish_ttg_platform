#!/usr/bin/env node
/**
 * 验收脚本：读回 seed-full-demo.mjs 造的数据，按「数据发生了什么」汇总。
 * 只读，不改任何东西。用法：node tools/demo/verify-full-demo.mjs
 */
const BASE = process.env.DEMO_BASE || 'http://127.0.0.1:8080'
const PREFIX = '全流程·'

const login = async (u, p) => {
  const r = await fetch(BASE + '/api/auth/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify({ loginName: u, password: p })
  })
  return (await r.json()).data.token
}

const main = async () => {
  const token = await login('demo_shop', 'Demo12345')
  const h = { Authorization: 'Bearer ' + token }
  const g = async (p) => (await (await fetch(BASE + p, { headers: h })).json()).data

  const scenarios = await g('/api/scenarios/mine')
  const scenario = scenarios.find((s) => s.scenarioName.startsWith(PREFIX))
  const chapters = await g('/api/scenarios/' + scenario.scenarioId + '/chapters')
  const maps = (await g('/api/maps/mine')).filter((m) => m.mapName.startsWith(PREFIX))
  const mapReport = []
  for (const m of maps) {
    const cells = await g('/api/maps/' + m.mapId + '/cells')
    const types = [...new Set(cells.map((c) => c.cellType))].sort()
    const placements = await g('/api/maps/' + m.mapId + '/buildings')
    const chars = await g('/api/maps/' + m.mapId + '/characters')
    mapReport.push({
      name: m.mapName, size: m.rowCount + '×' + m.colCount, type: m.mapType,
      cellTypes: types, buildings: placements.length,
      characters: chars.map((c) => c.characterName)
    })
  }
  const buildingList = (await g('/api/buildings/mine')).filter((b) => b.buildingName.startsWith(PREFIX))
  const buildings = []
  for (const b of buildingList) {
    const detail = await g('/api/buildings/' + b.buildingId)
    buildings.push({ ...b, cells: detail.cells || [] })
  }
  const allNpc = await g('/api/npc-characters')
  const npcs = allNpc.filter((c) => c.characterName.startsWith(PREFIX) && c.characterKind === 'NPC')
  const fixed = allNpc.filter((c) => c.characterKind === 'FIXED_BUILDING' && c.characterName.startsWith(PREFIX))
  const skills = (await g('/api/skills?scope=mine')).filter((x) => x.skillName.startsWith(PREFIX))
  const talents = (await g('/api/talents?scope=mine')).filter((x) => x.talentName.startsWith(PREFIX))
  const items = (await g('/api/items?scope=mine')).filter((x) => x.itemName.startsWith(PREFIX))
  const buffs = (await g('/api/buffs?scope=mine')).filter((x) => x.buffName.startsWith(PREFIX))
  const campaign = (await g('/api/campaigns/mine')).find((c) => c.campaignName.startsWith(PREFIX))
  const sessions = campaign ? await g('/api/campaigns/' + campaign.campaignId + '/sessions') : []
  const battles = campaign ? await g('/api/campaigns/' + campaign.campaignId + '/battles') : []
  const board = campaign ? await g('/api/campaigns/' + campaign.campaignId + '/board') : null
  const wv = await g('/api/scenarios/' + scenario.scenarioId + '/worldview').catch(() => null)

  const gear = []
  const gearedNames = ['港务官', '矿工头', '沼泽祭司', '灯塔守夜人']
  for (const n of npcs.filter((x) => gearedNames.some((g) => x.characterName.includes(g)))) {
    const list = await g('/api/characters/' + n.characterId + '/items')
    gear.push({ npc: n.characterName, equipped: (list.items || []).filter((i) => i.equipSlot).map((i) => i.itemName + '@' + i.equipSlot) })
  }

  console.log(JSON.stringify({
    scenario: { name: scenario.scenarioName, chapters: chapters.length, status: scenario.status },
    chapters: chapters.map((c) => c.chapterNo + '·' + c.chapterName),
    maps: mapReport,
    buildings: buildings.map((b) => b.buildingName + '（' + (b.cells || []).length + ' 格）'),
    npcs: npcs.map((n) => n.characterName + '（' + n.characterKind + '，Lv' + n.level + '）'),
    fixedBuildings: fixed.map((n) => n.characterName),
    skills: skills.map((s) => s.skillName + '（' + s.skillType + '，消耗 ' + (s.costs || []).length
      + ' 条，增减益 ' + (s.buffs || []).length + ' 条，冷却 ' + (s.cooldownRounds || 0) + ' 回合）'),
    talents: talents.map((t) => t.talentName),
    items: items.map((i) => i.itemName + '（' + i.itemType + '）'),
    buffs: buffs.map((b) => b.buffName + '（' + b.buffCategory + '）'),
    campaign: campaign ? {
      campaignCharacters: (await g('/api/campaigns/' + campaign.campaignId + '/characters'))
        .filter((c) => c.status === 'ACTIVE')
        .reduce((acc, c) => { acc[c.characterKind] = (acc[c.characterKind] || 0) + 1; return acc }, {}),
      name: campaign.campaignName, status: campaign.status,
      currentChapterNo: campaign.currentChapterNo,
      sessions: sessions.length,
      battles: battles.map((b) => b.status),
      board: board ? {
        map: board.mapName, mapSource: board.mapSource,
        characters: (board.characters || []).length,
        visionEnabled: board.vision ? board.vision.enabled : null
      } : null
    } : null,
    worldview: wv ? wv.worldviewTitle : null,
    gear
  }, null, 2))
}

main().catch((e) => { console.error('VERIFY-FAILED: ' + e.message); process.exit(1) })
