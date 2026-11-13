package com.flyfish.prd;

import com.flyfish.prd.battle.BattleService;
import com.flyfish.prd.campaign.CampaignCharacterDtos;
import com.flyfish.prd.campaign.CampaignCharacterService;
import com.flyfish.prd.campaign.CampaignCharacterStatuses;
import com.flyfish.prd.campaign.CampaignDtos;
import com.flyfish.prd.campaign.CampaignService;
import com.flyfish.prd.campaign.CampaignStatuses;
import com.flyfish.prd.campaign.MemberStatuses;
import com.flyfish.prd.campaign.SessionStatuses;
import com.flyfish.prd.character.CharacterCampaignLockService;
import com.flyfish.prd.character.CharacterEntity;
import com.flyfish.prd.character.CharacterKinds;
import com.flyfish.prd.character.CharacterService;
import com.flyfish.prd.character.CharacterStatuses;
import com.flyfish.prd.characterability.CharacterAbilityDtos;
import com.flyfish.prd.characterability.CharacterAbilityService;
import com.flyfish.prd.characterability.SkillHoldStatuses;
import com.flyfish.prd.characterability.TalentHoldStatuses;
import com.flyfish.prd.demo.DemoDataSeeder;
import com.flyfish.prd.item.CharacterItemService;
import com.flyfish.prd.item.HoldStatuses;
import com.flyfish.prd.item.ItemDtos;
import com.flyfish.prd.item.ItemService;
import com.flyfish.prd.map.MapEntity;
import com.flyfish.prd.map.MapService;
import com.flyfish.prd.position.CharacterStaminaStore;
import com.flyfish.prd.position.PositionDtos;
import com.flyfish.prd.position.PositionService;
import com.flyfish.prd.position.PositionStatuses;
import com.flyfish.prd.profession.ProfessionService;
import com.flyfish.prd.race.RaceService;
import com.flyfish.prd.scenario.ChapterEntity;
import com.flyfish.prd.scenario.ChapterService;
import com.flyfish.prd.scenario.ContentStatuses;
import com.flyfish.prd.scenario.ScenarioEntity;
import com.flyfish.prd.scenario.ScenarioService;
import com.flyfish.prd.shelf.BookshelfEntity;
import com.flyfish.prd.shelf.BookshelfService;
import com.flyfish.prd.shelf.ScenarioShareService;
import com.flyfish.prd.shopgroup.ShopGroupService;
import com.flyfish.prd.skill.SkillService;
import com.flyfish.prd.talent.TalentService;
import com.flyfish.prd.user.UserRepository;
import com.flyfish.prd.warehouse.WarehouseService;
import com.flyfish.prd.warehouse.WarehouseTransferService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * **验收数据集**种子的判据（2026-11-01 用户手测口径）。
 *
 * 用户手测后的原话是两句：「测试数据要一个 NPC 两个玩家，格子里的物品 / 天赋 / 技能 / 装备 / 属性
 * 都不相同，等级 5」与「三章剧本，战役进到第一章末尾，可以进入第二章地图」。
 * 本类就是那两句话的可执行版本，四组判据：
 *
 * 1. **幂等**：连跑两次种子，验收数据集的行数不变（剧本 / 章节 / 地图 / 角色卡 / 战役角色卡 /
 *    场次 / 每个玩家的物品行 / 天赋行 / 已装配技能行），且各块都只有一份；
 * 2. **三张卡**：都是等级 5，五项属性之和 = 10 且三组两两不同，种族 / 性别 / 职业按验收表；
 * 3. **每人一套**：5 件物品（背包 + 武器 + 头 / 上身 / 下身）、5 件已装备、天赋 2 / 1 / 2、
 *    已装配技能 2 / 3 / 1，三人的物品 / 天赋 / 技能清单**两两不同**（断言集合不相等，不是只断言非空）；
 * 4. **战役与地图**：最新已结束场次的进度章节 = 验收剧本第一章、**只跑了一场**；
 *    第二章地图存在且属于第二章（只建不站人）；两个玩家都在团；三张卡在第一章地图的**不同格**上。
 *
 * 为什么用**独立库**（`target/it-db/demo-acceptance`）：种子会造演示店家 / 玩家 / 剧本 / 物品，
 * 一旦落进共享的 `target/it-db/api`，其它测试类看到的世界就悄悄变了（与
 * {@link DemoCampaignSeedTest} / {@link DemoRaceProfessionSeedTest} / {@link ProfessionCurveFlowTest}
 * 同一条理由）。独立库也让「验收数据集只有一份」这类数量断言有意义。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.datasource.url=jdbc:h2:file:./target/it-db/demo-acceptance;AUTO_SERVER=TRUE"
})
class DemoAcceptanceSeedTest extends AbstractApiTest {

    /** 三张验收卡的期望（种族名 / 性别 / 职业名 / 五项属性），与种子器的定义一一对应。 */
    private static final List<String> EXPECTED_RACES = List.of("精灵", "人类", "矮人");
    private static final List<String> EXPECTED_GENDERS = List.of("M", "M", "F");
    private static final List<String> EXPECTED_PROFESSIONS = List.of("战士", "法师", "盗贼");
    private static final List<List<Integer>> EXPECTED_ATTRS = List.of(
            List.of(4, 2, 1, 2, 1), List.of(1, 2, 4, 2, 1), List.of(2, 3, 1, 4, 0));

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private ScenarioService scenarioService;

    @Autowired
    private ChapterService chapterService;

    @Autowired
    private BookshelfService bookshelfService;

    @Autowired
    private ScenarioShareService shareService;

    @Autowired
    private ItemService itemService;

    @Autowired
    private RaceService raceService;

    @Autowired
    private ProfessionService professionService;

    @Autowired
    private ShopGroupService shopGroupService;

    @Autowired
    private WarehouseService warehouseService;

    @Autowired
    private CampaignService campaignService;

    @Autowired
    private MapService mapService;

    @Autowired
    private CharacterService characterService;

    @Autowired
    private CampaignCharacterService campaignCharacterService;

    @Autowired
    private BattleService battleService;

    @Autowired
    private PositionService positionService;

    @Autowired
    private CharacterStaminaStore staminaStore;

    @Autowired
    private TalentService talentService;

    @Autowired
    private SkillService skillService;

    @Autowired
    private CharacterItemService characterItemService;

    @Autowired
    private CharacterAbilityService characterAbilityService;

    @Autowired
    private WarehouseTransferService warehouseTransferService;

    // ==================== 判据 1：幂等 + 各块只有一份 ====================

    /**
     * 连跑两次种子：验收数据集的行数一个字都不变，且各块的数量与验收口径一致。
     *
     * 这是「重复启动不得重复建」的直接判据——种子器的幂等键全是名字 / 序号 / 角色 + 地图。
     */
    @Test
    void acceptanceDataSetIsSeededIdempotently() {
        demoDataSeeder().run(null);
        AcceptanceSnapshot first = snapshot();
        demoDataSeeder().run(null);
        AcceptanceSnapshot second = snapshot();

        assertThat(second)
                .as("重复种子不得多建任何验收数据（含每个玩家的物品行 / 天赋行 / 已装配技能行）")
                .isEqualTo(first);
        assertThat(first)
                .as("验收数据集各块数量（剧本 1 / 章节 3 / 地图 3 / 卡 3 / 战役 1 / 战役卡 3 / "
                        + "场次 1 / 物品行 15 / 已装备 15 / 天赋行 5 / 已装配技能 6）")
                .isEqualTo(new AcceptanceSnapshot(1, 3, 3, 3, 1, 3, 1, 15, 15, 5, 6));

        // 剧本 / 章节：逐章发布 → 再发布剧本（验收口径：三章都可玩）
        String shopId = demoUserId(DemoDataSeeder.SHOP_LOGIN);
        ScenarioEntity scenario = acceptanceScenario(shopId);
        assertThat(scenario.getStatus()).as("验收剧本必须已发布（否则开不了团）")
                .isEqualTo(ContentStatuses.SCENARIO_PUBLISHED);
        for (ChapterEntity chapter : chaptersOf(scenario, shopId)) {
            assertThat(chapter.getStatus())
                    .as("章节「%s」必须已发布（剧本发布的前置）", chapter.getChapterName())
                    .isEqualTo(ContentStatuses.CHAPTER_PUBLISHED);
        }
        assertThat(bookshelfByName(shopId)).as("验收书架「%s」应当存在",
                DemoDataSeeder.ACCEPTANCE_SHELF_NAME).isNotNull();
    }

    // ==================== 判据 2：三张卡都是 5 级、属性两两不同 ====================

    /**
     * 三张卡：都是等级 5、五项属性之和 = 10（演示种族值全空，等价于契约 §25.2 第 5 条）、
     * 三组属性两两不同，种族 / 性别 / 职业与验收表一致（都被启用，能进战役）。
     */
    @Test
    void threeCardsAreLevelFiveWithDistinctNumbers() {
        demoDataSeeder().run(null);
        List<CharacterEntity> cards = acceptanceCards();

        Set<List<Integer>> attributeCombos = new HashSet<>();
        Set<String> races = new LinkedHashSet<>();
        Set<String> professions = new LinkedHashSet<>();
        Set<String> raceGenderProfession = new HashSet<>();
        for (int i = 0; i < cards.size(); i++) {
            CharacterEntity card = cards.get(i);
            String label = card.getCharacterName();

            assertThat(card.getLevel()).as("卡「%s」必须是 %s 级", label,
                    DemoDataSeeder.ACCEPTANCE_CARD_LEVEL).isEqualTo(DemoDataSeeder.ACCEPTANCE_CARD_LEVEL);
            assertThat(card.getStatus()).as("卡「%s」必须已启用（草稿卡放不进战役）", label)
                    .isEqualTo(CharacterStatuses.CHARACTER_ACTIVE);

            List<Integer> attrs = List.of(card.getStrength(), card.getConstitution(),
                    card.getSpirit(), card.getAgility(), card.getCharm());
            assertThat(attrs).as("卡「%s」五项属性（力/体/精/敏/魅）", label).isEqualTo(EXPECTED_ATTRS.get(i));
            assertThat(attrs.stream().mapToInt(Integer::intValue).sum())
                    .as("卡「%s」五项属性之和必须恰好 10（契约 §25.2 第 5 条）", label)
                    .isEqualTo(10);
            attributeCombos.add(attrs);

            String raceName = raceService.detail(card.getRaceId()).raceName();
            String professionName = professionService.detail(card.getProfessionId()).professionName();
            assertThat(raceName).as("卡「%s」的种族", label).isEqualTo(EXPECTED_RACES.get(i));
            assertThat(card.getGender()).as("卡「%s」的性别", label).isEqualTo(EXPECTED_GENDERS.get(i));
            assertThat(professionName).as("卡「%s」的职业", label).isEqualTo(EXPECTED_PROFESSIONS.get(i));

            races.add(raceName);
            professions.add(professionName);
            raceGenderProfession.add(raceName + "/" + card.getGender() + "/" + professionName);
        }

        assertThat(attributeCombos).as("三张卡的五项属性必须两两不同").hasSize(3);
        assertThat(races).as("三张卡的种族必须两两不同").hasSize(3);
        assertThat(professions).as("三张卡的职业必须两两不同").hasSize(3);
        assertThat(raceGenderProfession).as("三张卡的「种族/性别/职业」必须两两不同").hasSize(3);
    }

    // ==================== 判据 3：每人一套物品 / 装备 / 天赋 / 技能，三人两两不同 ====================

    /**
     * 每张卡都有自己的一套：5 件物品定义（背包 + 武器 + 头 / 上身 / 下身）、**5 件都已装备**、
     * 天赋与已装配技能数量按验收口径（2/2、1/3、2/1）；三人的物品 / 天赋 / 技能清单**两两不同**。
     */
    @Test
    void eachCardHasItsOwnItemsTalentsAndEquippedSkills() {
        demoDataSeeder().run(null);
        List<CharacterEntity> cards = acceptanceCards();
        List<Set<String>> itemSets = new ArrayList<>();
        List<Set<String>> talentSets = new ArrayList<>();
        List<Set<String>> skillSets = new ArrayList<>();

        for (int i = 0; i < cards.size(); i++) {
            CharacterEntity card = cards.get(i);
            String ownerId = card.getUserId();

            ItemDtos.CharacterItemsView items = characterItemService.list(card.getCharacterId(), ownerId);
            Set<String> itemNames = new LinkedHashSet<>();
            int equipped = 0;
            for (ItemDtos.CharacterItemView row : items.items()) {
                if (!HoldStatuses.HELD.equals(row.status())) {
                    continue;
                }
                itemNames.add(row.itemName());
                if (row.equipSlot() != null) {
                    equipped++;
                }
            }
            assertThat(itemNames).as("卡「%s」应当持有 5 件不重名的验收物品（背包 + 武器 + 三件防具）",
                    card.getCharacterName()).hasSize(5);
            assertThat(equipped).as("卡「%s」的 5 件物品都必须装上（否则界面上看不出「装备了」）",
                    card.getCharacterName()).isEqualTo(5);

            CharacterAbilityDtos.CharacterAbilitiesView abilities =
                    characterAbilityService.abilities(card.getCharacterId(), ownerId);
            Set<String> talentNames = new LinkedHashSet<>();
            for (CharacterAbilityDtos.CharacterTalentView row : abilities.talents()) {
                talentNames.add(row.talentName());
                assertThat(row.status()).as("卡「%s」的天赋「%s」必须在生效中", card.getCharacterName(),
                        row.talentName()).isEqualTo(TalentHoldStatuses.EFFECTIVE);
            }
            Set<String> equippedSkillNames = new LinkedHashSet<>();
            for (CharacterAbilityDtos.CharacterSkillView row : abilities.skills()) {
                if (SkillHoldStatuses.EQUIPPED.equals(row.status())) {
                    equippedSkillNames.add(row.skillName());
                }
            }
            assertThat(talentNames.size()).as("卡「%s」的天赋数量（NPC 2 / 玩家1 1 / 玩家2 2）",
                    card.getCharacterName()).isEqualTo(i == 1 ? 1 : 2);
            assertThat(equippedSkillNames.size())
                    .as("卡「%s」已装配技能数量（NPC 2 / 玩家1 3 / 玩家2 1）", card.getCharacterName())
                    .isEqualTo(i == 1 ? 3 : (i == 0 ? 2 : 1));

            itemSets.add(itemNames);
            talentSets.add(talentNames);
            skillSets.add(equippedSkillNames);
        }

        assertThat(itemSets.get(0)).as("三人的物品清单必须两两不同（NPC vs 玩家1）")
                .isNotEqualTo(itemSets.get(1));
        assertThat(itemSets.get(1)).as("三人的物品清单必须两两不同（玩家1 vs 玩家2）")
                .isNotEqualTo(itemSets.get(2));
        assertThat(itemSets.get(0)).as("三人的物品清单必须两两不同（NPC vs 玩家2）")
                .isNotEqualTo(itemSets.get(2));
        assertThat(talentSets.get(0)).as("三人的天赋清单必须两两不同（NPC vs 玩家1）")
                .isNotEqualTo(talentSets.get(1));
        assertThat(talentSets.get(1)).as("三人的天赋清单必须两两不同（玩家1 vs 玩家2）")
                .isNotEqualTo(talentSets.get(2));
        assertThat(talentSets.get(0)).as("三人的天赋清单必须两两不同（NPC vs 玩家2）")
                .isNotEqualTo(talentSets.get(2));
        assertThat(skillSets.get(0)).as("三人的技能清单必须两两不同（NPC vs 玩家1）")
                .isNotEqualTo(skillSets.get(1));
        assertThat(skillSets.get(1)).as("三人的技能清单必须两两不同（玩家1 vs 玩家2）")
                .isNotEqualTo(skillSets.get(2));
        assertThat(skillSets.get(0)).as("三人的技能清单必须两两不同（NPC vs 玩家2）")
                .isNotEqualTo(skillSets.get(2));

        // 定义层：15 条物品 / 5 条天赋 / 6 条技能（按名判存在，重复种子不重复插）
        for (String itemName : DemoDataSeeder.acceptanceItemNames()) {
            assertThat(itemService.existsByName(itemName)).as("验收物品定义「%s」应当存在", itemName).isTrue();
        }
        for (String talentName : DemoDataSeeder.ACCEPTANCE_TALENT_NAMES) {
            assertThat(talentIdByName(talentName)).as("验收天赋定义「%s」应当存在", talentName).isNotNull();
        }
        for (String skillName : DemoDataSeeder.ACCEPTANCE_SKILL_NAMES) {
            assertThat(skillIdByName(skillName)).as("验收技能定义「%s」应当存在", skillName).isNotNull();
        }
    }

    // ==================== 判据 4：战役推进到第一章末尾 + 第二章地图存在 ====================

    /**
     * 战役：挂验收剧本、人数上限 ≥ 2、两个玩家都在团、三张卡都在战役里且 `ACTIVE`；
     * **只跑了第 1 场**且已结束，最新进度章节 = 验收剧本第一章（桌面地图 = 第一章地图）；
     * **第二章地图存在**且属于第二章，但**只建不站人**；三张卡在第一章地图的不同格上。
     */
    @Test
    void campaignRunsToTheEndOfChapterOneAndChapterTwoMapExists() {
        demoDataSeeder().run(null);
        String shopId = demoUserId(DemoDataSeeder.SHOP_LOGIN);
        ScenarioEntity scenario = acceptanceScenario(shopId);
        ChapterEntity chapter1 = chapterOf(scenario, shopId, 1);
        ChapterEntity chapter2 = chapterOf(scenario, shopId, 2);
        CampaignDtos.CampaignView campaign = acceptanceCampaign(shopId);

        assertThat(campaign.playerLimit()).as("验收战役人数上限必须 ≥ 2（用户口径两个玩家）")
                .isGreaterThanOrEqualTo(2);
        assertThat(campaign.status()).as("开始过场次的战役应当进行中")
                .isEqualTo(CampaignStatuses.ONGOING);

        // 两个玩家都在团
        Set<String> activeMemberIds = new HashSet<>();
        for (CampaignDtos.CampaignMemberView member
                : campaignService.listMembers(campaign.campaignId(), shopId)) {
            if (MemberStatuses.ACTIVE.equals(member.status())) {
                activeMemberIds.add(member.userId());
            }
        }
        assertThat(activeMemberIds)
                .as("两个演示玩家都必须在验收战役里在团")
                .contains(demoUserId(DemoDataSeeder.PLAYER_LOGIN),
                        demoUserId(DemoDataSeeder.ACCEPTANCE_PLAYER2_LOGIN));

        // 三张卡都在战役里且在用
        List<CampaignCharacterDtos.CampaignCharacterView> campaignCharacters =
                campaignCharacterService.list(campaign.campaignId(), shopId);
        assertThat(campaignCharacters).as("验收战役里恰好三张角色卡").hasSize(3);
        for (CampaignCharacterDtos.CampaignCharacterView row : campaignCharacters) {
            assertThat(row.status()).as("战役角色卡「%s」必须在用", row.characterName())
                    .isEqualTo(CampaignCharacterStatuses.ACTIVE);
        }

        // 只跑了第 1 场，且已结束；进度章节 = 第一章
        List<CampaignDtos.SessionView> sessions =
                campaignService.listSessions(campaign.campaignId(), shopId);
        assertThat(sessions).as("验收战役只建第 1 场（保持「第一章末尾、第二章还没开始」）").hasSize(1);
        CampaignDtos.SessionView session = sessions.get(0);
        assertThat(session.status()).as("第 1 场应当已结束").isEqualTo(SessionStatuses.FINISHED);
        assertThat(session.progressChapterId()).as("第 1 场的进度章节 = 验收剧本第一章")
                .isEqualTo(chapter1.getChapterId());

        // 第二章地图存在且属于第二章；第一章地图上三张卡在不同格；第二章地图上不站人
        List<MapEntity> maps = mapsOf(shopId, scenario);
        MapEntity chapter1Map = maps.stream()
                .filter(map -> chapter1.getChapterId().equals(map.getChapterId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError("验收第一章地图应当存在"));
        MapEntity chapter2Map = maps.stream()
                .filter(map -> chapter2.getChapterId().equals(map.getChapterId()))
                .findFirst()
                .orElseThrow(() -> new AssertionError(
                        "验收第二章地图**必须存在**（用户口径：战役可以进入第二章）"));
        assertThat(chapter1Map.getRowCount()).as("第一章地图 8×8").isEqualTo(8);
        assertThat(chapter1Map.getColCount()).as("第一章地图 8×8").isEqualTo(8);
        assertThat(chapter2Map.getRowCount()).as("第二章地图 8×8").isEqualTo(8);
        assertThat(chapter2Map.getColCount()).as("第二章地图 8×8").isEqualTo(8);
        assertThat(onMapPositionCount(chapter2Map.getMapId()))
                .as("第二章地图只建不站人（用户口径：只证明可以进入）").isZero();

        Set<String> cells = new LinkedHashSet<>();
        for (CharacterEntity card : acceptanceCards()) {
            PositionDtos.PositionView position = positionService.view(card.getCharacterId(),
                    card.getUserId(), chapter1Map.getMapId());
            assertThat(position.status()).as("验收卡「%s」应当落在第一章地图上", card.getCharacterName())
                    .isEqualTo(PositionStatuses.ON_MAP);
            cells.add(position.rowNo() + "," + position.colNo());
        }
        assertThat(cells).as("三张卡必须落在第一章地图上的**不同**格（同格会撞 40913）").hasSize(3);
    }

    // ==================== 辅助 ====================

    /** 一次快照：验收数据集每块的行数（两次种子后必须完全相等）。 */
    private record AcceptanceSnapshot(int scenarios, int chapters, int maps, int cards, int campaigns,
                                      int campaignCharacters, int sessions, int cardItems,
                                      int equippedItems, int talents, int equippedSkills) {
    }

    private AcceptanceSnapshot snapshot() {
        String shopId = demoUserId(DemoDataSeeder.SHOP_LOGIN);
        ScenarioEntity scenario = acceptanceScenario(shopId);
        List<ChapterEntity> chapters = chaptersOf(scenario, shopId);
        List<MapEntity> maps = mapsOf(shopId, scenario);
        List<CharacterEntity> cards = acceptanceCards();
        CampaignDtos.CampaignView campaign = acceptanceCampaign(shopId);
        List<CampaignCharacterDtos.CampaignCharacterView> campaignCharacters =
                campaignCharacterService.list(campaign.campaignId(), shopId);
        List<CampaignDtos.SessionView> sessions =
                campaignService.listSessions(campaign.campaignId(), shopId);

        int cardItems = 0;
        int equippedItems = 0;
        int talents = 0;
        int equippedSkills = 0;
        for (CharacterEntity card : cards) {
            for (ItemDtos.CharacterItemView row : characterItemService
                    .list(card.getCharacterId(), card.getUserId()).items()) {
                if (HoldStatuses.HELD.equals(row.status())) {
                    cardItems++;
                    if (row.equipSlot() != null) {
                        equippedItems++;
                    }
                }
            }
            CharacterAbilityDtos.CharacterAbilitiesView abilities =
                    characterAbilityService.abilities(card.getCharacterId(), card.getUserId());
            talents += abilities.talents().size();
            for (CharacterAbilityDtos.CharacterSkillView row : abilities.skills()) {
                if (SkillHoldStatuses.EQUIPPED.equals(row.status())) {
                    equippedSkills++;
                }
            }
        }
        return new AcceptanceSnapshot(1, chapters.size(), maps.size(), cards.size(), 1,
                campaignCharacters.size(), sessions.size(), cardItems, equippedItems, talents,
                equippedSkills);
    }

    /** 手工造一个种子器实例（它在测试上下文里不是 Bean：`app.demo.enabled` 默认关闭）。 */
    private DemoDataSeeder demoDataSeeder() {
        return new DemoDataSeeder(userRepository, userService, scenarioService, chapterService,
                bookshelfService, shareService, itemService, raceService, professionService,
                shopGroupService, warehouseService, campaignService, mapService, characterService,
                campaignCharacterService, battleService, positionService, staminaStore,
                talentService, skillService, characterItemService, characterAbilityService,
                warehouseTransferService, new CharacterCampaignLockService(jdbc));
    }

    private String demoUserId(String loginName) {
        String userId = jdbc.queryForObject(
                "select user_id from public.t_user where login_name = ?", String.class, loginName);
        assertThat(userId).as("演示账号 %s 应当存在", loginName).isNotBlank();
        return userId;
    }

    private ScenarioEntity acceptanceScenario(String shopId) {
        for (ScenarioEntity scenario : scenarioService.listMine(shopId)) {
            if (DemoDataSeeder.ACCEPTANCE_SCENARIO_NAME.equals(scenario.getScenarioName())) {
                return scenario;
            }
        }
        throw new AssertionError("验收剧本应当存在：" + DemoDataSeeder.ACCEPTANCE_SCENARIO_NAME);
    }

    private List<ChapterEntity> chaptersOf(ScenarioEntity scenario, String shopId) {
        return chapterService.listVisibleByScenario(scenario.getScenarioId(), shopId);
    }

    private ChapterEntity chapterOf(ScenarioEntity scenario, String shopId, int chapterNo) {
        for (ChapterEntity chapter : chaptersOf(scenario, shopId)) {
            if (chapter.getChapterNo() != null && chapter.getChapterNo() == chapterNo) {
                return chapter;
            }
        }
        throw new AssertionError("验收剧本第 " + chapterNo + " 章应当存在");
    }

    /** 验收剧本下三章各自的地图（按 chapterId 命中）。 */
    private List<MapEntity> mapsOf(String shopId, ScenarioEntity scenario) {
        Set<String> chapterIds = new HashSet<>();
        for (ChapterEntity chapter : chaptersOf(scenario, shopId)) {
            chapterIds.add(chapter.getChapterId());
        }
        List<MapEntity> maps = new ArrayList<>();
        for (MapEntity map : mapService.listMine(shopId)) {
            if (chapterIds.contains(map.getChapterId())) {
                maps.add(map);
            }
        }
        return maps;
    }

    private BookshelfEntity bookshelfByName(String shopId) {
        for (BookshelfEntity shelf : bookshelfService.listMine(shopId)) {
            if (DemoDataSeeder.ACCEPTANCE_SHELF_NAME.equals(shelf.getBookshelfName())) {
                return shelf;
            }
        }
        return null;
    }

    /** 三张验收卡：NPC 属演示店家、两张玩家卡各属一个玩家（顺序固定：NPC / 玩家1 / 玩家2）。 */
    private List<CharacterEntity> acceptanceCards() {
        List<CharacterEntity> cards = new ArrayList<>();
        cards.add(characterOf(demoUserId(DemoDataSeeder.SHOP_LOGIN), CharacterKinds.NPC,
                DemoDataSeeder.ACCEPTANCE_NPC_CARD_NAME));
        cards.add(characterOf(demoUserId(DemoDataSeeder.PLAYER_LOGIN), CharacterKinds.PLAYER,
                DemoDataSeeder.ACCEPTANCE_PLAYER1_CARD_NAME));
        cards.add(characterOf(demoUserId(DemoDataSeeder.ACCEPTANCE_PLAYER2_LOGIN),
                CharacterKinds.PLAYER, DemoDataSeeder.ACCEPTANCE_PLAYER2_CARD_NAME));
        return cards;
    }

    private CharacterEntity characterOf(String ownerId, String kind, String characterName) {
        for (CharacterEntity character : characterService.listMine(ownerId, kind)) {
            if (characterName.equals(character.getCharacterName())) {
                return character;
            }
        }
        throw new AssertionError("验收角色卡「" + characterName + "」应当存在（卡主 " + ownerId + "）");
    }

    private CampaignDtos.CampaignView acceptanceCampaign(String shopId) {
        for (CampaignDtos.CampaignView campaign : campaignService.listMine(shopId)) {
            if (DemoDataSeeder.ACCEPTANCE_CAMPAIGN_NAME.equals(campaign.campaignName())) {
                return campaign;
            }
        }
        throw new AssertionError("验收战役应当存在：" + DemoDataSeeder.ACCEPTANCE_CAMPAIGN_NAME);
    }

    /** 这张图上 `ON_MAP` 的位置行条数（第二章地图必须为 0）。 */
    private int onMapPositionCount(String mapId) {
        return jdbc.queryForObject(
                "select count(*) from public.t_character_position where map_id = ? and status = 'ON_MAP'",
                Integer.class, mapId);
    }

    private String talentIdByName(String talentName) {
        return talentService.list(null, true).stream()
                .filter(talent -> talentName.equals(talent.talentName()))
                .map(talent -> talent.talentId())
                .findFirst()
                .orElse(null);
    }

    private String skillIdByName(String skillName) {
        return skillService.list(null, true).stream()
                .filter(skill -> skillName.equals(skill.skillName()))
                .map(skill -> skill.skillId())
                .findFirst()
                .orElse(null);
    }
}
