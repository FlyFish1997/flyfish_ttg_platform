package com.flyfish.prd;

import com.flyfish.prd.security.Roles;
import com.flyfish.prd.user.UserEntity;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * MCP 适配层「内容创作 + 定义与价格」全功能域的端到端验证（2026-12-19）。
 *
 * 与 {@link McpFlowTest} 的分工：那边盯协议、鉴权闸门、标注与发现/新建类；
 * 这边把本轮新开放的写操作按页面业务链逐个真调一遍，并用 REST 回读核对——
 * MCP 返回「没报错」不算通过，数据必须真的落到库里、状态真的变了。
 */
class McpDomainFlowTest extends AbstractApiTest {

    private static final String PROTOCOL_VERSION = "2025-06-18";
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private record Account(String userId, String loginName, String token, String session) {
    }

    // ==================== 内容创作：世界观 / 剧本 / 章节 / 禁用清单 / 分享 / 书架 ====================

    @Test
    void contentCreationToolsAreFullyOpen() {
        Account admin = admin("it_mcpd_admin_" + suffix);
        String group = createShopGroup(admin.token(), "MCP内容组-" + suffix);
        Account a = account(Roles.SHOP, "it_mcpd_a_" + suffix, group);
        Account b = account(Roles.SHOP, "it_mcpd_b_" + suffix, group);

        // ---------- 世界观：建 → 改 → 查 → 授权 → 撤回 → 停/启 ----------
        String wvId = str(ok(a, "create_worldview", in(map(
                "worldviewTitle", "MCP世界观-" + suffix, "worldviewContent", "初稿"))).get("worldviewId"));
        assertThat(raw(a, "list_my_worldviews", map())).contains(wvId);
        ok(a, "update_worldview", in(map("worldviewId", wvId,
                "worldviewTitle", "MCP世界观改-" + suffix, "worldviewContent", "二稿")));
        Map<String, Object> wv = ok(a, "get_worldview", map("worldviewId", wvId));
        assertThat(wv.get("worldviewTitle")).isEqualTo("MCP世界观改-" + suffix);
        assertThat(wv.get("worldviewContent")).isEqualTo("二稿");

        String wvShareId = str(ok(a, "share_worldview", map("worldviewId", wvId, "toUserId", b.userId())).get("shareId"));
        assertThat(raw(a, "list_worldview_shares", map("worldviewId", wvId))).contains(wvShareId);
        assertThat(raw(b, "list_shared_worldviews", map())).contains(wvId);
        assertThat(raw(a, "list_attachable_worldviews", map())).contains(wvId);
        ok(a, "revoke_worldview_share", map("worldviewId", wvId, "shareId", wvShareId));
        assertThat(raw(b, "list_shared_worldviews", map())).doesNotContain(wvId);

        assertThat(ok(a, "disable_worldview", map("worldviewId", wvId)).get("status")).isEqualTo("DISABLED");
        assertThat(ok(a, "enable_worldview", map("worldviewId", wvId)).get("status")).isEqualTo("ENABLED");

        // ---------- 剧本：建（挂世界观）→ 改 → 世界观挂/解挂/挂回 ----------
        String scenarioId = str(ok(a, "create_scenario", in(map(
                "scenarioName", "MCP剧本-" + suffix, "worldviewId", wvId))).get("scenarioId"));
        assertThat(ok(a, "get_scenario", map("scenarioId", scenarioId)).get("scenarioName")).isEqualTo("MCP剧本-" + suffix);
        Map<String, Object> updated = ok(a, "update_scenario", in(map("scenarioId", scenarioId,
                "scenarioName", "MCP剧本改-" + suffix, "scenarioSummary", "简介")));
        assertThat(updated.get("scenarioName")).isEqualTo("MCP剧本改-" + suffix);
        assertThat(updated.get("scenarioSummary")).isEqualTo("简介");
        assertThat(ok(a, "get_scenario_worldview", map("scenarioId", scenarioId)).get("worldviewId")).isEqualTo(wvId);

        ok(a, "set_scenario_worldview", map("scenarioId", scenarioId, "worldviewId", null));
        assertThat(ok(a, "get_scenario_worldview", map("scenarioId", scenarioId)).get("source")).isEqualTo("NONE");
        ok(a, "set_scenario_worldview", map("scenarioId", scenarioId, "worldviewId", wvId));
        assertThat(ok(a, "get_scenario_worldview", map("scenarioId", scenarioId)).get("worldviewId")).isEqualTo(wvId);

        // ---------- 禁用清单：候选 → 整体保存 → 读回 ----------
        String talentId = str(ok(a, "create_talent", in(map("talentName", "禁天赋-" + suffix))).get("talentId"));
        String skillId = str(ok(a, "create_skill", in(map("skillName", "禁技能-" + suffix, "skillType", "ACTIVE",
                "costs", List.of(map("costType", "PROFESSION", "costAmount", 1))))).get("skillId"));
        String itemId = str(ok(a, "create_item", in(map("itemName", "禁物品-" + suffix, "itemType", "OTHER", "volume", 1))).get("itemId"));
        assertThat(raw(a, "list_scenario_forbidden_candidates", map("scenarioId", scenarioId, "forbiddenType", "TALENT"))).contains(talentId);
        assertThat(raw(a, "list_scenario_forbidden_candidates", map("scenarioId", scenarioId, "forbiddenType", "SKILL"))).contains(skillId);
        assertThat(raw(a, "list_scenario_forbidden_candidates", map("scenarioId", scenarioId, "forbiddenType", "ITEM"))).contains(itemId);

        ok(a, "save_scenario_forbidden", in(map("scenarioId", scenarioId,
                "talentIds", List.of(talentId), "skillIds", List.of(skillId), "itemIds", List.of(itemId))));
        Map<String, Object> forbidden = ok(a, "get_scenario_forbidden", map("scenarioId", scenarioId));
        assertThat(forbidden.toString()).contains(talentId).contains(skillId).contains(itemId);

        // ---------- 剧本分享 / 别人分享给我的 ----------
        String scenarioShareId = str(ok(a, "share_scenario", map("scenarioId", scenarioId, "toUserId", b.userId())).get("shareId"));
        assertThat(raw(a, "list_scenario_shares", map("scenarioId", scenarioId))).contains(scenarioShareId);
        assertThat(raw(b, "list_shares_to_me", map())).contains(scenarioId);
        ok(a, "revoke_scenario_share", map("scenarioId", scenarioId, "shareId", scenarioShareId));
        assertThat(raw(b, "list_shares_to_me", map())).doesNotContain(scenarioId);

        // ---------- 剧本下章节：建 → 读 → 改 → 发布/撤回 ----------
        String chapterId = str(ok(a, "create_scenario_chapter", in(map(
                "scenarioId", scenarioId, "chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"))).get("chapterId"));
        assertThat(ok(a, "get_chapter", map("chapterId", chapterId)).get("chapterContent")).isEqualTo("正文");
        assertThat(ok(a, "update_chapter", in(map("chapterId", chapterId, "chapterName", "第一章改"))).get("chapterName")).isEqualTo("第一章改");
        assertThat(ok(a, "publish_chapter", map("chapterId", chapterId)).get("status")).isEqualTo("PUBLISHED");
        assertThat(ok(a, "unpublish_chapter", map("chapterId", chapterId)).get("status")).isEqualTo("DRAFT");

        // ---------- 独立章节：建 → 列表 → 挂载 → 摘除 → 发布 → 转让 ----------
        String standaloneId = str(ok(a, "create_standalone_chapter", in(map("chapterName", "独立章-" + suffix))).get("chapterId"));
        assertThat(raw(a, "list_my_standalone_chapters", map())).contains(standaloneId);
        assertThat(ok(a, "update_chapter", in(map("chapterId", standaloneId, "chapterContent", "独立正文"))).get("chapterContent")).isEqualTo("独立正文");
        assertThat(ok(a, "attach_chapter", in(map("chapterId", standaloneId, "scenarioId", scenarioId, "chapterNo", 2))).get("scenarioId")).isEqualTo(scenarioId);
        assertThat(ok(a, "detach_chapter", map("chapterId", standaloneId)).get("scenarioId")).isNull();
        assertThat(ok(a, "publish_chapter", map("chapterId", standaloneId)).get("status")).isEqualTo("PUBLISHED");
        Map<String, Object> transferredChapter = ok(a, "transfer_chapter", map("chapterId", standaloneId, "toUserId", b.userId()));
        assertThat(transferredChapter.get("creatorId")).isEqualTo(b.userId());
        assertThat(ok(b, "get_chapter", map("chapterId", standaloneId)).get("chapterId")).isEqualTo(standaloneId);

        // ---------- 剧本状态机：章全部发布后 发布 → 撤回 → 发布 → 归档 → 恢复 ----------
        ok(a, "publish_chapter", map("chapterId", chapterId));
        assertThat(ok(a, "publish_scenario", map("scenarioId", scenarioId)).get("status")).isEqualTo("PUBLISHED");
        assertThat(ok(a, "unpublish_scenario", map("scenarioId", scenarioId)).get("status")).isEqualTo("DRAFT");
        assertThat(ok(a, "publish_scenario", map("scenarioId", scenarioId)).get("status")).isEqualTo("PUBLISHED");
        assertThat(ok(a, "archive_scenario", map("scenarioId", scenarioId)).get("status")).isEqualTo("ARCHIVED");
        assertThat(ok(a, "unarchive_scenario", map("scenarioId", scenarioId)).get("status")).isEqualTo("PUBLISHED");

        // ---------- 书架：建 → 列表 → 改名 → 上架/下架 → 停/启 → 详情 ----------
        String shelfId = str(ok(a, "create_bookshelf", map("bookshelfName", "MCP书架-" + suffix)).get("bookshelfId"));
        assertThat(raw(a, "list_my_bookshelves", map())).contains(shelfId);
        assertThat(ok(a, "update_bookshelf", map("bookshelfId", shelfId, "bookshelfName", "MCP书架改-" + suffix)).get("bookshelfName"))
                .isEqualTo("MCP书架改-" + suffix);
        assertThat(ok(a, "shelve_scenario", map("bookshelfId", shelfId, "scenarioId", scenarioId)).get("scenarioId")).isEqualTo(scenarioId);
        assertThat(raw(a, "get_bookshelf", map("bookshelfId", shelfId))).contains(scenarioId);
        ok(a, "delist_scenario", map("bookshelfId", shelfId, "scenarioId", scenarioId));
        assertThat(ok(a, "disable_bookshelf", map("bookshelfId", shelfId)).get("status")).isEqualTo("DISABLED");
        assertThat(ok(a, "enable_bookshelf", map("bookshelfId", shelfId)).get("status")).isEqualTo("ENABLED");

        // ---------- 转让：剧本与世界观（已发布剧本才可转；转后 B 能读到） ----------
        assertThat(ok(a, "transfer_scenario", map("scenarioId", scenarioId, "toUserId", b.userId())).get("creatorId")).isEqualTo(b.userId());
        ResponseEntity<Map> restScenario = get("/api/scenarios/" + scenarioId, b.token());
        assertThat(restScenario.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(restScenario).get("creatorId")).isEqualTo(b.userId());

        assertThat(ok(a, "transfer_worldview", map("worldviewId", wvId, "toUserId", b.userId())).get("creatorId")).isEqualTo(b.userId());
        ResponseEntity<Map> restWorldview = get("/api/worldviews/" + wvId, b.token());
        assertThat(restWorldview.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(data(restWorldview).get("creatorId")).isEqualTo(b.userId());
    }

    // ==================== 定义与价格：物品 / 技能 / 天赋 / 增减益 / 定价 / 发放 / 价格表 / 图片 ====================

    @Test
    void definitionAndPriceToolsAreFullyOpen() {
        Account admin = admin("it_mcpd_admin2_" + suffix);
        String group = createShopGroup(admin.token(), "MCP定义组-" + suffix);
        Account shop = account(Roles.SHOP, "it_mcpd_def_" + suffix, group);
        Account player = account(Roles.PLAYER, "it_mcpd_pl_" + suffix, group);

        // ---------- 物品：建 → 读 → 改（整体替换）→ 停 → 启 ----------
        String itemId = str(ok(shop, "create_item", in(map("itemName", "MCP物品-" + suffix, "itemType", "OTHER", "volume", 1))).get("itemId"));
        assertThat(ok(shop, "get_item", map("itemId", itemId)).get("itemName")).isEqualTo("MCP物品-" + suffix);
        Map<String, Object> updatedItem = ok(shop, "update_item", in(map(
                "itemId", itemId, "itemName", "MCP物品改-" + suffix, "itemType", "OTHER",
                "volume", 2, "itemDesc", "改后说明")));
        assertThat(updatedItem.get("itemName")).isEqualTo("MCP物品改-" + suffix);
        assertThat(updatedItem.get("volume")).isEqualTo(2);
        assertThat(updatedItem.get("itemDesc")).isEqualTo("改后说明");
        assertThat(data(get("/api/items/" + itemId, shop.token())).get("itemName")).isEqualTo("MCP物品改-" + suffix);
        assertThat(ok(shop, "disable_item", map("itemId", itemId)).get("status")).isEqualTo("DISABLED");
        assertThat(raw(shop, "list_items", map("status", "DISABLED"))).contains(itemId);
        assertThat(ok(shop, "enable_item", map("itemId", itemId)).get("status")).isEqualTo("ENABLED");

        // 计价货币（CURRENCY + isCurrency=1）
        String goldId = str(ok(shop, "create_item", in(map("itemName", "MCP金币-" + suffix,
                "itemType", "CURRENCY", "volume", 0, "stackable", 1, "isCurrency", 1))).get("itemId"));

        // ---------- 技能：建（含 rangeType / cooldownRounds）→ 读 → 改 → 停/启 → 定价 → 发给玩家 ----------
        Map<String, Object> createdSkill = ok(shop, "create_skill", in(map(
                "skillName", "MCP技能-" + suffix, "skillType", "ACTIVE", "damageValue", 5,
                "costs", List.of(map("costType", "PROFESSION", "costAmount", 1)),
                "rangeType", "SINGLE", "cooldownRounds", 1)));
        String skillId = str(createdSkill.get("skillId"));
        assertThat(createdSkill.get("rangeType")).isEqualTo("SINGLE");
        assertThat(createdSkill.get("cooldownRounds")).isEqualTo(1);
        assertThat(ok(shop, "get_skill", map("skillId", skillId)).get("skillName")).isEqualTo("MCP技能-" + suffix);

        Map<String, Object> updatedSkill = ok(shop, "update_skill", in(map(
                "skillId", skillId, "skillName", "MCP技能改-" + suffix, "skillType", "ACTIVE",
                "damageValue", 8, "skillDesc", "改后说明", "effectDesc", "效果",
                "costDesc", "1 职业点", "costs", List.of(map("costType", "PROFESSION", "costAmount", 1)),
                "useRange", 1, "effectRange", 0, "iconUrl", "", "effects", List.of(), "buffs", List.of(),
                "rangeType", "SINGLE", "cooldownRounds", 2)));
        assertThat(updatedSkill.get("skillName")).isEqualTo("MCP技能改-" + suffix);
        assertThat(updatedSkill.get("cooldownRounds")).isEqualTo(2);
        assertThat(data(get("/api/skills/" + skillId, shop.token())).get("skillName")).isEqualTo("MCP技能改-" + suffix);

        assertThat(ok(shop, "set_skill_price", in(map("skillId", skillId, "currencyItemId", goldId, "price", 100))).get("price")).isEqualTo(100);
        assertThat(raw(shop, "list_skill_prices", map("skillId", skillId))).contains(goldId);
        assertThat(ok(shop, "disable_skill_price", map("skillId", skillId, "currencyItemId", goldId)).get("status")).isEqualTo("DISABLED");
        assertThat(ok(shop, "enable_skill_price", map("skillId", skillId, "currencyItemId", goldId)).get("status")).isEqualTo("ENABLED");
        assertThat(ok(shop, "disable_skill", map("skillId", skillId)).get("status")).isEqualTo("DISABLED");
        assertThat(raw(shop, "list_skills", map("status", "DISABLED"))).contains(skillId);
        assertThat(ok(shop, "enable_skill", map("skillId", skillId)).get("status")).isEqualTo("ENABLED");

        Map<String, Object> skillGrant = ok(shop, "grant_skill_to_players", map("skillId", skillId, "playerIds", List.of(player.userId())));
        assertThat(skillGrant.get("grantedCount")).isEqualTo(1);

        // ---------- 天赋：建 → 读 → 改 → 定价 → 发给玩家 → 停/启 ----------
        String talentId = str(ok(shop, "create_talent", in(map("talentName", "MCP天赋-" + suffix))).get("talentId"));
        Map<String, Object> updatedTalent = ok(shop, "update_talent", in(map(
                "talentId", talentId, "talentName", "MCP天赋改-" + suffix, "talentDesc", "改后说明",
                "effectDesc", "效果", "firstStrike", 0, "iconUrl", "", "effects", List.of())));
        assertThat(updatedTalent.get("talentName")).isEqualTo("MCP天赋改-" + suffix);
        assertThat(ok(shop, "get_talent", map("talentId", talentId)).get("talentDesc")).isEqualTo("改后说明");
        assertThat(data(get("/api/talents/" + talentId, shop.token())).get("talentName")).isEqualTo("MCP天赋改-" + suffix);

        assertThat(ok(shop, "set_talent_price", in(map("talentId", talentId, "currencyItemId", goldId, "price", 200))).get("price")).isEqualTo(200);
        assertThat(raw(shop, "list_talent_prices", map("talentId", talentId))).contains(goldId);
        assertThat(ok(shop, "disable_talent_price", map("talentId", talentId, "currencyItemId", goldId)).get("status")).isEqualTo("DISABLED");
        assertThat(ok(shop, "enable_talent_price", map("talentId", talentId, "currencyItemId", goldId)).get("status")).isEqualTo("ENABLED");
        Map<String, Object> talentGrant = ok(shop, "grant_talent_to_players", map("talentId", talentId, "playerIds", List.of(player.userId())));
        assertThat(talentGrant.get("grantedCount")).isEqualTo(1);
        assertThat(ok(shop, "disable_talent", map("talentId", talentId)).get("status")).isEqualTo("DISABLED");
        assertThat(ok(shop, "enable_talent", map("talentId", talentId)).get("status")).isEqualTo("ENABLED");

        // ---------- 增减益：建 → 读 → 列表 → 改（整体替换）→ 停/启 ----------
        Map<String, Object> createdBuff = ok(shop, "create_buff", in(map(
                "buffName", "MCP增减益-" + suffix, "buffCategory", "BUFF", "durationRounds", 2,
                "effects", List.of(map("effectTarget", "ATTR", "attrCode", "STRENGTH", "effectValue", 3)))));
        String buffId = str(createdBuff.get("buffId"));
        assertThat(createdBuff.get("status")).isEqualTo("ENABLED");
        assertThat(ok(shop, "get_buff", map("buffId", buffId)).get("buffName")).isEqualTo("MCP增减益-" + suffix);
        assertThat(raw(shop, "list_buffs", map())).contains(buffId);

        Map<String, Object> updatedBuff = ok(shop, "update_buff", in(map(
                "buffId", buffId, "buffName", "MCP增减益改-" + suffix, "buffCategory", "DEBUFF",
                "durationRounds", 3, "effectDesc", "改后效果",
                "effects", List.of(map("effectTarget", "ATTR", "attrCode", "AGILITY", "effectValue", -2)))));
        assertThat(updatedBuff.get("buffName")).isEqualTo("MCP增减益改-" + suffix);
        assertThat(updatedBuff.get("buffCategory")).isEqualTo("DEBUFF");
        assertThat(updatedBuff.toString()).contains("AGILITY").contains("-2");
        assertThat(ok(shop, "disable_buff", map("buffId", buffId)).get("status")).isEqualTo("DISABLED");
        assertThat(raw(shop, "list_buffs", map("status", "DISABLED"))).contains(buffId);
        assertThat(ok(shop, "enable_buff", map("buffId", buffId)).get("status")).isEqualTo("ENABLED");

        // ---------- 玩家名单 / 价格表 / 管理员代定价 ----------
        assertThat(raw(shop, "list_shop_players", map())).contains(player.userId());

        Map<String, Object> priceRow = ok(shop, "set_shop_price", in(map("itemId", itemId, "currencyItemId", goldId, "price", 50)));
        assertThat(priceRow.get("price")).isEqualTo(50);
        assertThat(raw(shop, "list_shop_prices", map())).contains(itemId).contains(goldId);
        // 管理员查看/代定价（shopId = 目标店家）；并列出可代定价的 SHOP 账号
        assertThat(raw(admin, "list_pricing_shops", map())).contains(shop.userId());
        assertThat(raw(admin, "list_shop_prices", map("shopId", shop.userId()))).contains(itemId);
        assertThat(ok(admin, "set_shop_price", in(map("shopId", shop.userId(), "itemId", itemId,
                "currencyItemId", goldId, "price", 60))).get("price")).isEqualTo(60);
        // 普通店家调 list_pricing_shops 被拒（与 REST 仅管理员同源）
        String denied = callTool(shop.token(), shop.session(), "list_pricing_shops", "{}");
        assertThat(denied).contains("\"isError\":true").contains("40300");

        // ---------- 图片上传：Base64 → 上传 URL ----------
        String pngBase64 = "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNkYPhfDwAChwGA60e6kgAAAABJRU5ErkJggg==";
        Map<String, Object> uploaded = ok(shop, "upload_image", in(map("fileName", "mcp-smoke.png", "contentBase64", pngBase64)));
        assertThat(str(uploaded.get("url"))).startsWith("/api/assets/uploads/");
    }

    // ==================== NPC 角色卡：改卡 / 启停 / 人格 / 物品 / 能力 / 授权 / 复制 / 转让 ====================

    @Test
    void npcToolsAreFullyOpen() {
        Account admin = admin("it_mcpd_admin3_" + suffix);
        String group = createShopGroup(admin.token(), "MCP-NPC组-" + suffix);
        Account a = account(Roles.SHOP, "it_mcpd_npca_" + suffix, group);
        Account b = account(Roles.SHOP, "it_mcpd_npcb_" + suffix, group);

        // 建卡（旧 create_npc_character 扩展：固定物建筑种类与三态立绘）
        Map<String, Object> created = ok(a, "create_npc_character", in(map(
                "characterName", "MCP NPC-" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "background", "初始背景", "level", 3,
                "strength", 2, "constitution", 4, "spirit", 2, "agility", 2, "charm", 0,
                "portraitLowUrl", "/api/assets/uploads/low.png", "portraitDeadUrl", "/api/assets/uploads/dead.png",
                "characterKind", "NPC")));
        String npcId = str(created.get("characterId"));
        assertThat(created.get("characterName")).isEqualTo("MCP NPC-" + suffix);
        assertThat(created.get("characterKind")).isEqualTo("NPC");
        assertThat(ok(a, "get_npc_character", map("characterId", npcId)).get("characterId")).isEqualTo(npcId);

        // 改卡：身份字段 + 7 项数值（只改非空项；数值口径由服务层校验）
        Map<String, Object> updated = ok(a, "update_npc_character", in(map(
                "characterId", npcId, "characterName", "MCP NPC改-" + suffix, "background", "改后背景",
                "level", 4, "strength", 3, "constitution", 4, "spirit", 2, "agility", 3, "charm", 0)));
        assertThat(updated.get("characterName")).isEqualTo("MCP NPC改-" + suffix);
        assertThat(updated.get("background")).isEqualTo("改后背景");
        assertThat(updated.get("level")).isEqualTo(4);
        assertThat(updated.get("strength")).isEqualTo(3);
        Map<String, Object> restCard = data(get("/api/npc-characters/" + npcId, a.token()));
        assertThat(restCard.get("characterName")).isEqualTo("MCP NPC改-" + suffix);
        assertThat(restCard.get("level")).isEqualTo(4);

        // 启停
        assertThat(ok(a, "disable_npc_character", map("characterId", npcId)).get("status")).isEqualTo("DISABLED");
        assertThat(ok(a, "enable_npc_character", map("characterId", npcId)).get("status")).isEqualTo("ACTIVE");

        // 读辅助：种族数值 / 有效属性 / 物品 / 能力 / 人格
        assertThat(raw(a, "list_race_attrs", map())).isNotBlank();
        assertThat(raw(a, "get_character_effective_attrs", map("characterId", npcId))).contains("characterId").contains(npcId);
        assertThat(ok(a, "get_npc_items", map("characterId", npcId))).containsKey("items");
        assertThat(ok(a, "get_npc_abilities", map("characterId", npcId))).containsKeys("talents", "skills");

        assertThat(ok(a, "get_npc_persona", map("characterId", npcId)).get("personaId")).isNull();
        // 决策协议 v2.0：NPC 只能绑定「本地 T_PERSONA.persona_id」，且人格启用、已同步、所属世界观已同步、属于卡主。
        String personaId = "per-" + suffix;
        String personaWorldviewId = "wvb-" + suffix;
        jdbc.update("insert into public.t_worldview (worldview_id, worldview_title, creator_id, status, ai_center_worldview_id, created_at, updated_at) "
                        + "values (?, ?, ?, 'ENABLED', ?, current_timestamp, current_timestamp)",
                personaWorldviewId, "MCP绑定世界观-" + suffix, a.userId(), "awv-" + suffix);
        jdbc.update("insert into public.t_persona (persona_id, persona_name, worldview_id, status, ai_center_persona_id, creator_id, created_at, updated_at) "
                        + "values (?, ?, ?, 'ENABLED', ?, ?, current_timestamp, current_timestamp)",
                personaId, "MCP绑定人格-" + suffix, personaWorldviewId, "api-" + suffix, a.userId());
        String legacyExternal = "persona-" + suffix;
        assertThat(callTool(a.token(), a.session(), "bind_npc_persona",
                MAPPER.writeValueAsString(map("characterId", npcId, "personaId", legacyExternal))))
                .contains("\"isError\":true").contains("人格不存在或已删除");
        assertThat(ok(a, "bind_npc_persona", map("characterId", npcId, "personaId", personaId)).get("personaId")).isEqualTo(personaId);
        assertThat(ok(a, "get_npc_persona", map("characterId", npcId)).get("personaId")).isEqualTo(personaId);
        ok(a, "bind_npc_persona", map("characterId", npcId, "personaId", ""));
        assertThat(ok(a, "get_npc_persona", map("characterId", npcId)).get("personaId")).isNull();

        // 卡上物品：先加背包并装备（散放非背包物品的前置规则），再加武器 → 读 → 装备 → 卸下 → 移除
        String backpackId = str(ok(a, "create_item", in(map(
                "itemName", "MCP背包-" + suffix, "itemType", "BACKPACK", "volume", 1, "capacity", 10))).get("itemId"));
        Map<String, Object> addedBackpack = ok(a, "add_npc_item", map("characterId", npcId, "itemId", backpackId, "quantity", 1));
        ok(a, "equip_npc_item", map("characterId", npcId,
                "characterItemId", str(addedBackpack.get("characterItemId")), "equipSlot", "BACKPACK"));

        String weaponId = str(ok(a, "create_item", in(map(
                "itemName", "MCP武器-" + suffix, "itemType", "WEAPON", "volume", 1,
                "weaponDamage", 5, "handHoldMode", "ONE_HAND"))).get("itemId"));
        Map<String, Object> added = ok(a, "add_npc_item", map("characterId", npcId, "itemId", weaponId, "quantity", 1));
        String characterItemId = str(added.get("characterItemId"));
        assertThat(added.get("itemId")).isEqualTo(weaponId);
        assertThat(raw(a, "get_npc_items", map("characterId", npcId))).contains(characterItemId);
        assertThat(ok(a, "equip_npc_item", map("characterId", npcId, "characterItemId", characterItemId, "equipSlot", "RIGHT_HAND"))
                .get("equipSlot")).isEqualTo("RIGHT_HAND");
        ok(a, "unequip_npc_item", map("characterId", npcId, "characterItemId", characterItemId));
        ok(a, "remove_npc_item", map("characterId", npcId, "characterItemId", characterItemId));
        assertThat(jdbc.queryForObject(
                "select status from public.t_character_item where character_item_id = ?", String.class, characterItemId))
                .as("移除后行状态应为 REMOVED").isEqualTo("REMOVED");

        // 卡上天赋 / 技能：授予 → 读 → 解除 → 刷新同步
        String talentId = str(ok(a, "create_talent", in(map("talentName", "MCP卡天赋-" + suffix))).get("talentId"));
        String skillId = str(ok(a, "create_skill", in(map("skillName", "MCP卡技能-" + suffix, "skillType", "ACTIVE",
                "costs", List.of(map("costType", "PROFESSION", "costAmount", 1))))).get("skillId"));
        Map<String, Object> talentRow = ok(a, "grant_character_talent", map("characterId", npcId, "talentId", talentId));
        String characterTalentId = str(talentRow.get("characterTalentId"));
        Map<String, Object> skillRow = ok(a, "grant_character_skill", map("characterId", npcId, "skillId", skillId));
        String characterSkillId = str(skillRow.get("characterSkillId"));
        String abilities = ok(a, "get_npc_abilities", map("characterId", npcId)).toString();
        assertThat(abilities).contains(characterTalentId).contains(characterSkillId);
        ok(a, "revoke_character_talent", map("characterId", npcId, "characterTalentId", characterTalentId));
        ok(a, "revoke_character_skill", map("characterId", npcId, "characterSkillId", characterSkillId));
        assertThat(ok(a, "refresh_character_abilities", map("characterId", npcId))).containsKey("skills");

        // 授权给同组店家：分享 → 列表 → 可复制 → 撤回 → 可复制列表清空 → 再授权 → 对方复制
        String shareId = str(ok(a, "share_npc_character", map("characterId", npcId, "toUserId", b.userId())).get("shareId"));
        assertThat(raw(a, "list_npc_shares", map("characterId", npcId))).contains(shareId);
        assertThat(raw(b, "list_copyable_npc_characters", map())).contains(npcId);
        ok(a, "revoke_npc_share", map("characterId", npcId, "shareId", shareId));
        assertThat(raw(b, "list_copyable_npc_characters", map())).doesNotContain(npcId);
        ok(a, "share_npc_character", map("characterId", npcId, "toUserId", b.userId()));
        Map<String, Object> copied = ok(b, "copy_npc_character", map("characterId", npcId));
        String copiedId = str(copied.get("characterId"));
        assertThat(copiedId).isNotEqualTo(npcId);
        assertThat(String.valueOf(copied.get("characterName"))).contains("MCP NPC改-" + suffix);
        assertThat(data(get("/api/npc-characters/" + copiedId, b.token())).get("userId")).isEqualTo(b.userId());

        // 转让给同组店家：转后 B 能查、A 不再能看到
        assertThat(ok(a, "transfer_npc_character", map("characterId", npcId, "toUserId", b.userId())).get("userId"))
                .isEqualTo(b.userId());
        assertThat(get("/api/npc-characters/" + npcId, b.token()).getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(get("/api/npc-characters/" + npcId, a.token()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    }

    // ==================== 地图 / 建筑：格子 / 落位 / 逐格与整栋 / 格增减益 / 固定物 / 站位 / 删除 ====================

    @Test
    void mapAndBuildingToolsAreFullyOpen() {
        Account admin = admin("it_mcpd_admin4_" + suffix);
        String group = createShopGroup(admin.token(), "MCP地图组-" + suffix);
        Account a = account(Roles.SHOP, "it_mcpd_mapa_" + suffix, group);
        Account b = account(Roles.SHOP, "it_mcpd_mapb_" + suffix, group);

        String scenarioId = str(ok(a, "create_scenario", in(map("scenarioName", "地图剧本-" + suffix))).get("scenarioId"));
        String chapterId = str(ok(a, "create_scenario_chapter", in(map(
                "scenarioId", scenarioId, "chapterNo", 1, "chapterName", "地图章"))).get("chapterId"));
        String mapId = str(ok(a, "create_map", in(map(
                "chapterId", chapterId, "mapName", "MCP地图-" + suffix,
                "rowCount", 4, "colCount", 4, "mapType", "OUTDOOR"))).get("mapId"));

        assertThat(ok(a, "get_map", map("mapId", mapId)).get("mapName")).isEqualTo("MCP地图-" + suffix);
        Map<String, Object> updatedMap = ok(a, "update_map", in(map(
                "mapId", mapId, "mapName", "MCP地图改-" + suffix, "mapType", "INDOOR", "effectDesc", "改后说明")));
        assertThat(updatedMap.get("mapName")).isEqualTo("MCP地图改-" + suffix);
        assertThat(updatedMap.get("mapType")).isEqualTo("INDOOR");
        assertThat(data(get("/api/maps/" + mapId, a.token())).get("mapName")).isEqualTo("MCP地图改-" + suffix);

        // 格子批量 upsert
        Map<String, Object> upserted = ok(a, "upsert_map_cells", in(map("mapId", mapId, "cells",
                List.of(map("rowNo", 0, "colNo", 0, "cellType", "GRASS", "passable", 1, "moveCost", 2, "effectDesc", "改格")))));
        assertThat(upserted.get("updated")).isEqualTo(1);
        List<Map<String, Object>> cells = listOf(raw(a, "list_map_cells", map("mapId", mapId)));
        Map<String, Object> cell00 = cells.stream()
                .filter(c -> Integer.valueOf(0).equals(c.get("rowNo")) && Integer.valueOf(0).equals(c.get("colNo")))
                .findFirst().orElseThrow();
        assertThat(cell00.get("moveCost")).isEqualTo(2);
        assertThat(cell00.get("effectDesc")).isEqualTo("改格");
        String cellId = str(cell00.get("mapCellId"));
        assertThat(raw(a, "list_cell_type_stamina", map())).isNotBlank();

        // 格增减益挂靠：建增减益 → 挂靠 → 列表 → 取消
        String buffId = str(ok(a, "create_buff", in(map("buffName", "MCP格增减益-" + suffix, "buffCategory", "BUFF",
                "durationRounds", 2, "effects", List.of(map("effectTarget", "ATTR", "attrCode", "STRENGTH", "effectValue", 2))))).get("buffId"));
        Map<String, Object> attached = ok(a, "attach_map_cell_buff", in(map(
                "mapId", mapId, "mapCellId", cellId, "buffId", buffId, "durationRounds", 3)));
        assertThat(attached.get("buffId")).isEqualTo(buffId);
        assertThat(attached.get("durationRounds")).isEqualTo(3);
        assertThat(raw(a, "list_map_cell_buffs", map("mapId", mapId))).contains(buffId);
        ok(a, "remove_map_cell_buff", map("mapId", mapId, "mapCellId", cellId, "buffId", buffId));
        assertThat(raw(a, "list_map_cell_buffs", map("mapId", mapId))).doesNotContain(buffId);

        // 建筑定义：建 → 读 → 改 → 停/启 → 授权/撤回/放弃/复制
        String buildingId = str(ok(a, "create_building", in(map("buildingName", "MCP建筑-" + suffix, "buildingDesc", "初始",
                "cells", List.of(
                        map("rowNo", 0, "colNo", 0, "cellType", "WATER", "passable", 1, "moveCost", 3, "isEntrance", 1),
                        map("rowNo", 0, "colNo", 1, "cellType", "GRASS", "passable", 1, "moveCost", 1, "isEntrance", 0))))).get("buildingId"));
        assertThat(ok(a, "get_building", map("buildingId", buildingId)).get("buildingName")).isEqualTo("MCP建筑-" + suffix);
        Map<String, Object> updatedBuilding = ok(a, "update_building", in(map(
                "buildingId", buildingId, "buildingName", "MCP建筑改-" + suffix, "buildingDesc", "改后", "destructible", 1)));
        assertThat(updatedBuilding.get("buildingName")).isEqualTo("MCP建筑改-" + suffix);
        assertThat(updatedBuilding.get("destructible")).isEqualTo(1);
        assertThat(data(get("/api/buildings/" + buildingId, a.token())).get("buildingName")).isEqualTo("MCP建筑改-" + suffix);
        assertThat(ok(a, "disable_building", map("buildingId", buildingId)).get("status")).isEqualTo("DISABLED");
        assertThat(ok(a, "enable_building", map("buildingId", buildingId)).get("status")).isEqualTo("ENABLED");

        String shareId = str(ok(a, "share_building", map("buildingId", buildingId, "toUserId", b.userId())).get("shareId"));
        assertThat(raw(a, "list_building_shares", map("buildingId", buildingId))).contains(shareId);
        assertThat(raw(b, "list_copyable_buildings", map())).contains(buildingId);
        Map<String, Object> copiedBuilding = ok(b, "copy_building", map("buildingId", buildingId));
        String copiedBuildingId = str(copiedBuilding.get("buildingId"));
        assertThat(copiedBuildingId).isNotEqualTo(buildingId);
        assertThat(copiedBuilding.get("ownerId")).isEqualTo(b.userId());
        ok(a, "revoke_building_share", map("buildingId", buildingId, "shareId", shareId));
        assertThat(raw(b, "list_copyable_buildings", map())).doesNotContain(shareId);
        String shareId2 = str(ok(a, "share_building", map("buildingId", buildingId, "toUserId", b.userId())).get("shareId"));
        assertThat(raw(b, "list_copyable_buildings", map())).contains(shareId2);
        ok(b, "abandon_building_share", map("buildingId", buildingId, "shareId", shareId2));
        assertThat(raw(b, "list_copyable_buildings", map())).doesNotContain(shareId2);

        // 地图落位：放 → 列表 → 逐格废墟/恢复 → 整栋摧毁/复原 → 撤下
        Map<String, Object> placed = ok(a, "place_map_building", in(map(
                "mapId", mapId, "buildingId", buildingId, "originRow", 1, "originCol", 1)));
        String mapBuildingId = str(placed.get("mapBuildingId"));
        assertThat(raw(a, "list_map_buildings", map("mapId", mapId))).contains(mapBuildingId);
        // 逐格废墟 / 恢复的 rowNo / colNo 是**地图绝对坐标**（落位原点 1,1 → 该格在图上也是 1,1）
        Map<String, Object> ruined = ok(a, "ruin_map_building_cell", in(map(
                "mapId", mapId, "mapBuildingId", mapBuildingId, "rowNo", 1, "colNo", 1, "passable", 1)));
        assertThat(ruined.toString()).contains("RUINS");
        Map<String, Object> restoredCell = ok(a, "restore_map_building_cell", in(map(
                "mapId", mapId, "mapBuildingId", mapBuildingId, "rowNo", 1, "colNo", 1)));
        assertThat(restoredCell.toString()).doesNotContain("RUINS");
        assertThat(ok(a, "destroy_map_building", map("mapId", mapId, "mapBuildingId", mapBuildingId)).get("status"))
                .isEqualTo("DESTROYED");
        assertThat(ok(a, "restore_map_building", map("mapId", mapId, "mapBuildingId", mapBuildingId)).get("status"))
                .isEqualTo("INTACT");
        assertThat(ok(a, "remove_map_building", map("mapId", mapId, "mapBuildingId", mapBuildingId)).get("status"))
                .isEqualTo("REMOVED");

        // 固定物建筑卡：建卡（FIXED_BUILDING，无性别/种族）→ 地图上放置 → 图上角色标记
        String fixedId = str(ok(a, "create_npc_character", in(map(
                "characterName", "MCP固定物-" + suffix, "characterKind", "FIXED_BUILDING"))).get("characterId"));
        Map<String, Object> fixedPlaced = ok(a, "place_fixed_building", in(map(
                "mapId", mapId, "characterId", fixedId, "rowNo", 3, "colNo", 3)));
        assertThat(fixedPlaced.get("mapId")).isEqualTo(mapId);
        String instanceId = str(fixedPlaced.get("characterId"));
        assertThat(instanceId).isNotEqualTo(fixedId);
        assertThat(raw(a, "list_map_characters", map("mapId", mapId))).contains(instanceId);

        // 角色站位：放 → 标记 → 离场 → 标记消失
        String npcId = str(ok(a, "create_npc_character", in(map(
                "characterName", "MCP站位NPC-" + suffix, "gender", "M", "raceId", fixtureRaceId()))).get("characterId"));
        ok(a, "place_character_on_map", in(map("characterId", npcId, "mapId", mapId, "rowNo", 2, "colNo", 2)));
        assertThat(raw(a, "list_map_characters", map("mapId", mapId))).contains(npcId);
        assertThat(raw(a, "leave_map", map("characterId", npcId, "mapId", mapId))).contains(npcId);
        assertThat(raw(a, "list_map_characters", map("mapId", mapId))).doesNotContain(npcId);

        // 建筑转让后由 B 删除；地图由 A 删除
        assertThat(ok(a, "transfer_building", map("buildingId", buildingId, "toUserId", b.userId())).get("ownerId"))
                .isEqualTo(b.userId());
        assertThat(ok(b, "delete_building", map("buildingId", buildingId)).get("status")).isEqualTo("DELETED");
        assertThat(raw(b, "list_my_buildings", map())).doesNotContain(buildingId);

        Map<String, Object> deletedMap = ok(a, "delete_map", map("mapId", mapId));
        assertThat(deletedMap.get("deleted")).isEqualTo(Boolean.TRUE);
        assertThat(raw(a, "list_my_maps", map())).doesNotContain(mapId);
    }

    // ==================== 内容创作：人格（本地 CRUD 全部开放） ====================

    @Test
    void personaToolsAreFullyOpenAndOwnerScoped() {
        Account a = account(Roles.SHOP, "it_mcpd_pa_" + suffix, null);
        Account b = account(Roles.SHOP, "it_mcpd_pb_" + suffix, null);
        String wv1 = str(ok(a, "create_worldview", in(map(
                "worldviewTitle", "MCP人格世界观-" + suffix, "worldviewContent", "世界观一"))).get("worldviewId"));
        String wv2 = str(ok(a, "create_worldview", in(map(
                "worldviewTitle", "MCP人格世界观二-" + suffix, "worldviewContent", "世界观二"))).get("worldviewId"));

        // 建：必须挂靠可见世界观；初始启用、creatorId 取令牌、标签归一
        Map<String, Object> created = ok(a, "create_persona", in(map(
                "personaName", "MCP人格-" + suffix,
                "worldviewId", wv1,
                "title", "守门人",
                "description", "沉默但可靠",
                "tags", "守门人， 冷静, 守门人")));
        String personaId = str(created.get("personaId"));
        assertThat(created.get("status")).isEqualTo("ENABLED");
        assertThat(created.get("creatorId")).isEqualTo(a.userId());
        assertThat(created.get("tags")).isEqualTo("守门人,冷静");
        assertThat(created.get("worldviewId")).isEqualTo(wv1);
        assertThat(created.get("worldviewName")).isEqualTo("MCP人格世界观-" + suffix);
        assertThat(created.get("aiCenterPersonaId")).isNull();
        assertThat(created).as("人格不再有 systemPrompt 字段，只保留 description（人格介绍）").doesNotContainKey("systemPrompt");

        // 列表 / 搜索 / 详情
        assertThat(raw(a, "list_personas", map())).contains(personaId);
        assertThat(raw(a, "list_personas", map("keyword", "可靠 守门人"))).contains(personaId);
        assertThat(raw(a, "list_personas", map("keyword", "不存在的词"))).doesNotContain(personaId);
        Map<String, Object> detail = ok(a, "get_persona", map("personaId", personaId));
        assertThat(detail.get("personaName")).isEqualTo("MCP人格-" + suffix);
        assertThat(detail.get("description")).isEqualTo("沉默但可靠");
        assertThat(detail).doesNotContainKey("systemPrompt");
        assertThat(detail.get("worldviewId")).isEqualTo(wv1);
        assertThat(detail.get("worldviewName")).isEqualTo("MCP人格世界观-" + suffix);
        assertThat(detail.get("aiCenterPersonaId")).isNull();

        // 改（部分更新：null 不改，空串清空；worldviewId 可改挂到另一个可见世界观）
        Map<String, Object> updated = ok(a, "update_persona", in(map(
                "personaId", personaId,
                "personaName", "MCP人格改-" + suffix,
                "worldviewId", wv2,
                "title", "",
                "tags", "向导, 可靠")));
        assertThat(updated.get("personaName")).isEqualTo("MCP人格改-" + suffix);
        assertThat(updated.get("title")).isNull();
        assertThat(updated.get("description")).isEqualTo("沉默但可靠");
        assertThat(updated.get("tags")).isEqualTo("向导,可靠");
        assertThat(updated.get("worldviewId")).isEqualTo(wv2);
        assertThat(updated.get("worldviewName")).isEqualTo("MCP人格世界观二-" + suffix);
        Map<String, Object> restAfterUpdate = data(get("/api/personas/" + personaId, a.token()));
        assertThat(restAfterUpdate.get("personaName")).isEqualTo("MCP人格改-" + suffix);
        assertThat(restAfterUpdate.get("description")).isEqualTo("沉默但可靠");
        assertThat(restAfterUpdate).doesNotContainKey("systemPrompt");
        assertThat(restAfterUpdate.get("worldviewId")).isEqualTo(wv2);
        assertThat(restAfterUpdate.get("worldviewName")).isEqualTo("MCP人格世界观二-" + suffix);

        // 停 / 启（幂等）并可按状态过滤
        assertThat(ok(a, "disable_persona", map("personaId", personaId)).get("status")).isEqualTo("DISABLED");
        assertThat(raw(a, "list_personas", map("status", "DISABLED"))).contains(personaId);
        assertThat(raw(a, "list_personas", map("status", "ENABLED"))).doesNotContain(personaId);
        assertThat(ok(a, "enable_persona", map("personaId", personaId)).get("status")).isEqualTo("ENABLED");

        // 他人的列表看不到；他人改删被归属规则拒绝（不是角色闸门 40300）
        assertThat(raw(b, "list_personas", map())).doesNotContain(personaId);
        String foreignUpdate = callTool(b.token(), b.session(), "update_persona",
                MAPPER.writeValueAsString(in(map("personaId", personaId, "personaName", "hijack"))));
        assertThat(foreignUpdate).contains("\"isError\":true");
        assertThat(toolText(foreignUpdate)).contains("只能查看或修改自己创建的人格").doesNotContain("40300");

        // 删（软删留痕）：列表消失，详情按 40435 报错，数据库行仍在且状态 DELETED
        assertThat(ok(a, "delete_persona", map("personaId", personaId)).get("status")).isEqualTo("DELETED");
        assertThat(raw(a, "list_personas", map())).doesNotContain(personaId);
        String afterDelete = callTool(a.token(), a.session(), "get_persona",
                MAPPER.writeValueAsString(map("personaId", personaId)));
        assertThat(afterDelete).contains("\"isError\":true");
        assertThat(toolText(afterDelete)).contains("人格不存在");
        ResponseEntity<Map> restDeleted = get("/api/personas/" + personaId, a.token());
        assertThat(restDeleted.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(jdbc.queryForObject("select status from public.t_persona where persona_id = ?",
                String.class, personaId)).isEqualTo("DELETED");
    }

    // ==================== MCP 调用辅助 ====================

    private Account admin(String loginName) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, Roles.ADMIN);
        String token = login(loginName, DEFAULT_PASSWORD);
        return new Account(user.getUserId(), loginName, token, initialize(token));
    }

    private Account account(String role, String loginName, String groupId) {
        UserEntity user = userService.createUser(loginName, DEFAULT_PASSWORD, loginName, role, groupId);
        String token = login(loginName, DEFAULT_PASSWORD);
        return new Account(user.getUserId(), loginName, token, initialize(token));
    }

    /** 调用工具并断言不是错误结果，返回原始 JSON 文本（数组结果用这个）。 */
    private String raw(Account account, String tool, Map<String, Object> arguments) {
        String payload = callTool(account.token(), account.session(), tool, MAPPER.writeValueAsString(arguments));
        assertThat(payload).as("%s 不应报错：%s", tool, payload).doesNotContain("\"isError\":true");
        return toolText(payload);
    }

    /** 调用工具并断言不是错误结果，返回解析后的 JSON 对象。 */
    @SuppressWarnings("unchecked")
    private Map<String, Object> ok(Account account, String tool, Map<String, Object> arguments) {
        String payload = callTool(account.token(), account.session(), tool, MAPPER.writeValueAsString(arguments));
        assertThat(payload).as("%s 不应报错：%s", tool, payload).doesNotContain("\"isError\":true");
        String text = toolText(payload);
        return MAPPER.readValue(text, Map.class);
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> map(Object... kv) {
        Map<String, Object> m = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            m.put(String.valueOf(kv[i]), kv[i + 1]);
        }
        return m;
    }

    /** 包装成单 input record 的参数形状。 */
    private Map<String, Object> in(Map<String, Object> body) {
        return Map.of("input", body);
    }

    @SuppressWarnings("unchecked")
    private List<Map<String, Object>> listOf(String json) {
        Object parsed = MAPPER.readValue(json, List.class);
        assertThat(parsed).as("应当是一个 JSON 数组").isInstanceOf(List.class);
        return (List<Map<String, Object>>) parsed;
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> asMap(Object value) {
        assertThat(value).as("应当是一个 JSON 对象").isInstanceOf(Map.class);
        return (Map<String, Object>) value;
    }

    private String str(Object value) {
        assertThat(value).as("id 字段不应为空").isNotNull();
        return String.valueOf(value);
    }

    // ---------- MCP JSON-RPC 辅助（与 McpFlowTest 同一套手写 Streamable HTTP 读法） ----------

    private String initialize(String token) {
        String body = "{\"jsonrpc\":\"2.0\",\"id\":1,\"method\":\"initialize\",\"params\":{"
                + "\"protocolVersion\":\"" + PROTOCOL_VERSION + "\",\"capabilities\":{},"
                + "\"clientInfo\":{\"name\":\"junit-domain\",\"version\":\"1\"}}}";
        ResponseEntity<byte[]> resp = raw(token, null, body);
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        return resp.getHeaders().getFirst("Mcp-Session-Id");
    }

    private String callTool(String token, String sessionId, String name, String argsJson) {
        ResponseEntity<byte[]> resp = raw(token, sessionId,
                "{\"jsonrpc\":\"2.0\",\"id\":3,\"method\":\"tools/call\",\"params\":{\"name\":\""
                        + name + "\",\"arguments\":" + argsJson + "}}");
        assertThat(resp.getStatusCode()).isEqualTo(HttpStatus.OK);
        String body = utf8(resp);
        String payload;
        String trimmed = body.stripLeading();
        if (trimmed.startsWith("{")) {
            payload = body;
        } else {
            StringBuilder sb = new StringBuilder();
            for (String line : body.split("\n")) {
                if (line.startsWith("data:")) {
                    sb.append(line.substring(5).trim());
                }
            }
            payload = sb.toString();
        }
        return payload;
    }

    private ResponseEntity<byte[]> raw(String token, String sessionId, String body) {
        RestClient.RequestBodySpec spec = client.method(HttpMethod.POST).uri("/mcp")
                .contentType(MediaType.APPLICATION_JSON)
                .accept(MediaType.APPLICATION_JSON, MediaType.TEXT_EVENT_STREAM);
        if (token != null) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        if (sessionId != null) {
            spec.header("Mcp-Session-Id", sessionId);
        }
        return spec.body(body).retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(byte[].class);
    }

    private String utf8(ResponseEntity<byte[]> resp) {
        byte[] body = resp.getBody();
        return body == null ? "" : new String(body, StandardCharsets.UTF_8);
    }

    @SuppressWarnings("unchecked")
    private String toolText(String payload) {
        Map<String, Object> root = MAPPER.readValue(payload, Map.class);
        Map<String, Object> result = (Map<String, Object>) root.get("result");
        List<Object> content = (List<Object>) result.get("content");
        return String.valueOf(((Map<String, Object>) content.getFirst()).get("text"));
    }
}
