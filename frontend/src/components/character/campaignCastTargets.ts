import { campaignApi, campaignCharacterApi } from '../../api/endpoints'
import type { CampaignCharacterView } from '../../api/types'

/**
 * **战斗外「指名目标」的候选加载**（`docs/接口契约.md` **§41.6**，批次 34 · D56）。
 *
 * 契约口径：战斗外施放 / 使用支持**指名目标**——默认自己；候选 = 该角色所在**未结束战役**的
 * **在用（`ACTIVE`）角色卡**；**从战役角色卡页进入时固定该战役**。
 *
 * 为什么需要这个模块：战役内两个新端点
 * （`POST /api/campaigns/{campaignId}/characters/{casterCampaignCharacterId}/skills/{skillId}/cast`
 * 与 `.../items/{itemId}/use`）都要求**施放者本人在本战役的角色卡行 ID**
 * （`casterCampaignCharacterId`）与目标行 ID，而角色卡本身只有 `characterId` —— 所以要先找到
 * 「这张卡在哪个未结束战役里是在用的」，即一次 `campaignCharacterApi.list(campaignId)`。
 *
 * 发现范围（不新增接口，全部用既有只读端点）：
 * - 固定战役（从战役角色卡页进入）：只查该战役，不再枚举；
 * - 未固定：`GET /api/campaigns/mine`（店家我开的）+ `GET /api/campaigns/joined`（玩家我参加的），
 *   两个都试、失败/无权限的那一侧忽略（`Promise.allSettled`），再逐个战役查角色卡名单。
 *
 * 拿不到任何候选时**不报错**：面板退回「只能以自己为目标」（character-scoped 端点，行为同批次 32/33）。
 */

/** 一个可选的目标（`value = ''` 表示自己，走 character-scoped 端点）。 */
export interface CampaignCastTargetOption {
  /** 传给 `el-select` 的值：`''` = 自己（本卡）；其它 = `campaignId|casterCcId|targetCcId` 编码。 */
  value: string
  /** 下拉可见文案：`战役名 · 角色卡名`（固定战役不带战役名前缀）。 */
  label: string
  campaignId: string
  /** **施放者**在本战役的角色卡行 ID（战役内端点要它）。 */
  casterCampaignCharacterId: string
  /** 目标在本战役的角色卡行 ID。 */
  targetCampaignCharacterId: string
}

/** 一个「这张卡在其中是在用」的未结束战役上下文。 */
export interface CampaignCastContext {
  campaignId: string
  campaignName: string
  casterCampaignCharacterId: string
  /** 该战役全部在用角色卡（含施放者自己）。 */
  activeCards: CampaignCharacterView[]
}

export interface CampaignCastTargets {
  contexts: CampaignCastContext[]
  options: CampaignCastTargetOption[]
  /** 给界面显示的一句说明（候选为空时说明为什么只能选自己）。 */
  hint: string
}

export interface CampaignCastTargetParams {
  characterId: string
  /** 从战役角色卡页进入时固定该战役（§41.6）。 */
  campaignId?: string
  /** 固定战役时，施放者在本战役的角色卡行（页面已知，传进来可免一次「按 characterId 猜行」）。 */
  campaignCharacterId?: string
  /** 固定战役的战役名（只用于下拉文案，可缺省）。 */
  campaignName?: string
}

interface CampaignBrief {
  campaignId: string
  campaignName: string
}

/** 目标值编码：`campaignId|casterCcId|targetCcId`（三个都是 32 位 ID，不含 `|`，可安全切分）。 */
function encodeTargetValue(campaignId: string, casterCcId: string, targetCcId: string): string {
  return `${campaignId}|${casterCcId}|${targetCcId}`
}

/** 依次尝试两个「我的战役」列表：店家开的（mine）与玩家参加的（joined），按 campaignId 去重。 */
async function discoverOpenCampaigns(): Promise<CampaignBrief[]> {
  const found = new Map<string, string>()
  const results = await Promise.allSettled([campaignApi.listMine(), campaignApi.joinedMine()])
  for (const result of results) {
    if (result.status !== 'fulfilled') {
      continue // 另一侧的端点对这个账号可能 403（店家没有「参加的战役」/ 玩家不能看「我开的」）——忽略
    }
    for (const campaign of result.value ?? []) {
      if (!campaign?.campaignId || found.has(campaign.campaignId)) {
        continue
      }
      found.set(campaign.campaignId, campaign.campaignName ?? '')
    }
  }
  return Array.from(found, ([campaignId, campaignName]) => ({ campaignId, campaignName }))
}

/**
 * 读「这张卡能指名的目标」。
 *
 * 失败的战役（不可见 / 名单读不到）**跳过**，不影响其它战役；整体失败由调用方兜底为「只能选自己」。
 */
export async function loadCampaignCastTargets(
  params: CampaignCastTargetParams
): Promise<CampaignCastTargets> {
  const characterId = params.characterId
  if (!characterId) {
    return { contexts: [], options: [], hint: '没有角色卡：只能以自己为目标' }
  }

  const campaigns: CampaignBrief[] = params.campaignId
    ? [{ campaignId: params.campaignId, campaignName: params.campaignName ?? '' }]
    : await discoverOpenCampaigns()

  const contexts: CampaignCastContext[] = []
  for (const campaign of campaigns) {
    let rows: CampaignCharacterView[] = []
    try {
      rows = (await campaignCharacterApi.list(campaign.campaignId)) ?? []
    } catch {
      continue // 这个战役不可见 / 名单读不到：不影响其它战役
    }
    const activeCards = rows.filter((row) => row.status === 'ACTIVE')
    // 施放者必须是本战役**在用**卡：固定战役优先用页面给的行 ID，否则按 characterId 找
    const caster = params.campaignCharacterId
      ? activeCards.find(
          (row) => row.campaignCharacterId === params.campaignCharacterId && row.characterId === characterId
        )
      : activeCards.find((row) => row.characterId === characterId)
    if (!caster) {
      continue
    }
    contexts.push({
      campaignId: campaign.campaignId,
      campaignName: campaign.campaignName,
      casterCampaignCharacterId: caster.campaignCharacterId,
      activeCards
    })
  }

  const options: CampaignCastTargetOption[] = []
  for (const context of contexts) {
    for (const card of context.activeCards) {
      const name = card.characterName ?? card.characterId
      options.push({
        value: encodeTargetValue(context.campaignId, context.casterCampaignCharacterId, card.campaignCharacterId),
        label: context.campaignName ? `${context.campaignName} · ${name}` : name,
        campaignId: context.campaignId,
        casterCampaignCharacterId: context.casterCampaignCharacterId,
        targetCampaignCharacterId: card.campaignCharacterId
      })
    }
  }

  const hint =
    options.length > 0
      ? `目标候选 = 该角色所在未结束战役的在用角色卡（${contexts.length} 个战役）；默认「自己」。` +
        '消耗（技能点数 / 持有物品）始终从**施放者卡**扣。'
      : '没有可指名的战役角色卡（角色不在任何未结束战役里，或本战役没有在用卡）：只能以自己为目标。'
  return { contexts, options, hint }
}
