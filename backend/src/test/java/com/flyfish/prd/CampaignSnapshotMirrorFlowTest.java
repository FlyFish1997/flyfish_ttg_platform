package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 战役快照 / NPC 镜像（契约 §72.4 / §130.5 / D95 / D161）：被删掉的
 * {@code CampaignSnapshotFlowTest} / {@code Batch136SnapshotBattleStatsFlowTest} 中**仍存在**的规则。
 *
 * <p>口径：NPC 拉进战役时镜像一份（T_CAMPAIGN_CHARACTER_SNAPSHOT），之后战役内读 / 写副本，
 * 实际卡改动**不影响**镜像；玩家卡没有副本，读 / 写实际卡。
 * 战役内 NPC 能力行只读：带 {@code campaignId} 调授予 / 解除 → 40000。
 */
class CampaignSnapshotMirrorFlowTest extends AbstractCampaignActionTest {

    @Test
    @DisplayName("NPC 拉卡后改实际卡不影响镜像读；玩家卡读实际卡（契约 §72.4 / D95 双轨）")
    void actualCardChangesDoNotLeakIntoMirrorButPlayerCardTracksActual() {
        World world = newWorld();
        String npcCard = data(post("/api/npc-characters", body(
                "characterName", "镜像NPC_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "background", "镜像那一刻的介绍"), world.token())).get("characterId").toString();
        post("/api/npc-characters/" + npcCard + "/enable", null, world.token());
        setChar(npcCard, "level", 1);
        setChar(npcCard, "strength", 3);
        setChar(npcCard, "constitution", 2);
        setChar(npcCard, "health_point", 21);
        setChar(npcCard, "max_health_point", 21);
        String npcCc = addCard(world, npcCard);

        String playerToken = loginPlayer("mirror");
        addMember(world, userIdOf(playerToken));
        String playerCard = data(post("/api/characters", body(
                "characterName", "实际玩家卡_" + suffix, "gender", "M", "raceId", fixtureRaceId(),
                "background", "玩家建卡介绍"), playerToken)).get("characterId").toString();
        post("/api/characters/" + playerCard + "/enable", null, playerToken);
        String playerCc = data(post("/api/campaigns/" + world.campaignId() + "/characters",
                Map.of("characterId", playerCard), world.token())).get("campaignCharacterId").toString();

        // 拉卡之后改两张实际卡：NPC 桌面值应仍是镜像值，玩家卡桌面值应跟着实际卡变
        setChar(npcCard, "strength", 9);
        setChar(npcCard, "health_point", 11);
        setChar(npcCard, "background", "实际卡改后的介绍");
        setChar(playerCard, "background", "玩家实际卡改后的介绍");

        Map<String, Object> npcRow = boardRow(world, npcCc);
        assertThat(npcRow.get("strength")).as("NPC 读镜像力量 3，不是实际卡 9").isEqualTo(3);
        assertThat(npcRow.get("healthPoint")).as("NPC 读镜像生命 21，不是实际卡 11").isEqualTo(21);
        assertThat(npcRow.get("background")).as("NPC 读镜像 background").isEqualTo("镜像那一刻的介绍");

        Map<String, Object> playerRow = boardRow(world, playerCc);
        assertThat(playerRow.get("background")).as("玩家卡读实际卡 background")
                .isEqualTo("玩家实际卡改后的介绍");
    }

    @Test
    @DisplayName("战役内伤害只写 NPC 镜像：镜像 100 → 89，实际卡仍 100（契约 §72.4 / D106）")
    void npcDamageWritesSnapshotNotActualCard() {
        World world = newWorld();
        startCampaign(world);
        String attackerCard = newNpc(world.token(), "镜像攻击者");
        String targetCard = newNpc(world.token(), "镜像挨打者");
        readyForAction(attackerCard);
        readyForAction(targetCard);
        setChar(attackerCard, "strength", 4);
        makeAlwaysHit(attackerCard, targetCard);
        setChar(targetCard, "health_point", 100);
        setChar(targetCard, "max_health_point", 100);
        String targetCc = addCard(world, targetCard);      // 走真实拉卡接口 → 镜像
        String attackerCc = campaignCharacter(world, attackerCard);
        place(attackerCard, world.mapId(), 0, 0);
        place(targetCard, world.mapId(), 0, 1);
        String weaponId = newWeapon("镜像测试武器", 7, 1);
        String characterItemId = giveItem(attackerCard, weaponId, 1, "RIGHT_HAND");

        Map<String, Object> action = actOk(world, body(
                "actionType", "WEAPON_DAMAGE",
                "actorCampaignCharacterId", attackerCc,
                "targetCampaignCharacterId", targetCc,
                "characterItemId", characterItemId));

        assertThat(intOf(action, "isHit")).isEqualTo(1);
        // 7 + 力量 4 + 精神 0 − 目标体质 0 − 目标力量 0 = 11
        assertThat(intOf(action, "damageValue")).isEqualTo(11);
        assertThat(intOf(action, "healthBefore")).as("受击前生命读镜像").isEqualTo(100);
        assertThat(intOf(action, "healthAfter")).isEqualTo(89);
        assertThat(snapshotInt(targetCc, "health")).as("扣血落镜像副本").isEqualTo(89);
        assertThat(charInt(targetCard, "health_point")).as("实际卡不参与战役扣血，仍是 100").isEqualTo(100);
    }

    @Test
    @DisplayName("战役内 NPC 能力行只读：带 campaignId 授予 / 解除 → 40000（契约 §130.5）")
    void npcAbilityRowsAreReadOnlyInsideCampaign() {
        World world = newWorld();
        String npcCard = newNpc(world.token(), "能力只读NPC");
        setChar(npcCard, "strength", 3);
        String skillId = newSkill("只读测试技能", 0);
        equipSkill(npcCard, skillId);                 // 夹具直插持有行；拉卡时会镜像
        String npcCc = addCard(world, npcCard);
        String characterSkillId = jdbc.queryForObject(
                "select character_skill_id from public.t_character_skill where character_id = ? and skill_id = ?",
                String.class, npcCard, skillId);

        ResponseEntity<Map> grant = post("/api/characters/" + npcCard + "/skills?campaignId="
                        + world.campaignId(),
                body("skillId", skillId), world.token());
        assertCode(grant, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        ResponseEntity<Map> revoke = post("/api/characters/" + npcCard + "/skills/"
                        + characterSkillId + "/revoke?campaignId=" + world.campaignId(),
                null, world.token());
        assertCode(revoke, HttpStatus.BAD_REQUEST, ErrorCode.PARAM_INVALID);

        assertThat(jdbc.queryForObject("select status from public.t_character_skill"
                        + " where character_skill_id = ?", String.class, characterSkillId))
                .as("被拒的解除不写实际卡").isEqualTo("EQUIPPED");
        assertThat(jdbc.queryForObject("select count(*) from public.t_campaign_character_snapshot"
                        + " where campaign_character_id = ?", Integer.class, npcCc))
                .as("拉卡后镜像行存在（只读闸门的前提）").isEqualTo(1);
    }

    // ---------- 读桌面某一行 ----------

    private Map<String, Object> boardRow(World world, String campaignCharacterId) {
        List<Map<String, Object>> rows = boardCharacters(world);
        return rows.stream().filter(row -> campaignCharacterId.equals(row.get("campaignCharacterId")))
                .findFirst().orElseThrow(() -> new AssertionError("桌面没有 " + campaignCharacterId));
    }
}
