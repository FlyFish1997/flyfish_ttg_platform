package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 63（契约 §4 种族 / 性别必选 + 默认立绘，§5 战役桌面立绘）的端到端判据。
 *
 * 这一批在角色卡上有两个**互相独立**的口径，混在一起就会互相掩盖，所以分开验：
 *
 * 1. **建卡时 `raceId` / `gender` 变成必填**（§4.1）。它是**入参**纪律：缺了就 `400/40000`。
 * 2. **默认立绘是读侧解析**（§4.3）。`T_CHARACTER.portrait_url` 只存「用户填了什么」，
 *    默认图在装配 `NpcCharacterView` 时才补。这条纪律的意义是**改默认图时历史卡跟着变**——
 *    若实现把默认值写进库，以后换素材就换不动了。所以判据不能只看响应里那个 URL，
 *    还必须压住「库里仍然是空」这件事（{@link #defaultPortraitIsResolvedOnReadNotWrittenToDatabase()}）。
 *
 * 立绘的解析规则（§1.3 `DefaultAssets.portraitUrl`）有一个**已声明的效力边界**：
 * 种族名映射**只认** `人类 / 精灵 / 矮人` 三条（与 `DemoDataSeeder.DEMO_RACES` 同名）。
 * 管理员自建的其它种族走兜底图——这不是缺陷，是契约写明的边界，所以本类用
 * {@link #adminAndRace(String)} 真造一个「兽人」来把它钉成判据，而不是当成"顺便也能映射"来写。
 *
 * 数据一律用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库，不能假设库是空的。
 * `T_RACE` **没有唯一约束**（`RaceRepository` 注释），所以种族按名复用、不重复插。
 */
class DefaultPortraitFlowTest extends AbstractApiTest {

    /** 契约 §1.3 冻结的兜底图：未知种族 / 性别 `U` / 未指定性别。 */
    private static final String GENERIC_PORTRAIT = "/api/assets/defaults/portrait-generic.png";

    private static final String HUMAN_MALE = "/api/assets/defaults/portrait-human-male.png";
    private static final String ELF_FEMALE = "/api/assets/defaults/portrait-elf-female.png";
    private static final String DWARF_MALE = "/api/assets/defaults/portrait-dwarf-male.png";

    // ==================== 一、必填（NPC 与玩家卡同规则）====================

    /**
     * 契约 §4.1：建 NPC 卡时 `raceId` **必填**——缺失与空白都是 `400 / 40000`。
     *
     * 两个输入一起验是有意的：`@NotBlank` 才同时覆盖两者，只加 `@NotNull` 会漏掉空白串。
     * 而空白串在生产上是真实输入（表单里点过又删掉），它若被当成"填了"就会走到
     * 引用校验第 8 条 → `404 / 40400`，前端把提示打到「这个种族不存在」而不是
     * 「种族必选」——**错误码是对的、提示是错的**，用户按提示去建一个叫「   」的种族，
     * 于是问题被推到下一层。所以这里断言的就是 `400`，不是 `404`。
     */
    @Test
    void npcCreateRequiresRaceId() {
        String shop = createShopAndLogin("it_b63p_npc_race_" + suffix);

        // 完全不给 raceId（给了 gender 是为了压住"必填是同一批加的"这一点）
        assertParamInvalid(post("/api/npc-characters",
                Map.of("characterName", "没填种族_" + suffix, "gender", "M"), shop),
                "NPC 建卡不给 raceId");

        // 空白串也算缺失（@NotBlank 才覆盖这一支）
        assertParamInvalid(post("/api/npc-characters",
                Map.of("characterName", "空白种族_" + suffix, "gender", "M", "raceId", "   "), shop),
                "NPC 建卡 raceId 为空白串（不能掉进 404「种族不存在」）");
    }

    /**
     * 契约 §4.1：建 NPC 卡时 `gender` **必填**——同上，缺失与空白都是 `400 / 40000`。
     *
     * 为什么两个字段要各写一条而不是合并：它们的**下游影响不同**。`gender` 缺失不会触发
     * 引用校验（它不是引用，是字典值），若实现只在 `raceId` 上加了 `@NotBlank` 就忘了它，
     * 合并写法里只要有一条先命中就会绿——表现出来就是「只填种族就能建卡」，
     * 而默认立绘的解析规则（§1.3）在这种卡上只能走兜底，用户永远拿不到对的立绘。
     */
    @Test
    void npcCreateRequiresGender() {
        String shop = createShopAndLogin("it_b63p_npc_gen_" + suffix);
        String raceId = adminAndRace("人类");

        assertParamInvalid(post("/api/npc-characters",
                Map.of("characterName", "没填性别_" + suffix, "raceId", raceId), shop),
                "NPC 建卡不给 gender");

        assertParamInvalid(post("/api/npc-characters",
                Map.of("characterName", "空白性别_" + suffix, "raceId", raceId, "gender", "   "), shop),
                "NPC 建卡 gender 为空白串");
    }

    /**
     * 契约 §4.1：**玩家卡与 NPC 卡同规则**——把上面两条的四种输入在 `/api/characters` 上再走一遍。
     *
     * 为什么要重复：这两条建卡链路是两个 Controller、两个请求 record
     * （`CreateNpcCharacterRequest` / `CreatePlayerCharacterRequest`），契约明说它们字段恰好一样
     * 但**是两个契约**。只在一边加 `@NotBlank` 是最容易发生的漏改，而玩家侧的后果更直接
     * ——玩家自己建卡，表单缺项却被放过，之后桌面拿不到立绘。
     */
    @Test
    void playerCreateHasTheSameRequiredRules() {
        String player = createUserAndLogin("it_b63p_pl_" + suffix, Roles.PLAYER);
        String raceId = adminAndRace("人类");

        assertParamInvalid(post("/api/characters",
                Map.of("characterName", "玩家没填种族_" + suffix, "gender", "M"), player),
                "玩家建卡不给 raceId");
        assertParamInvalid(post("/api/characters",
                Map.of("characterName", "玩家空白种族_" + suffix, "gender", "M", "raceId", "   "), player),
                "玩家建卡 raceId 为空白串");

        assertParamInvalid(post("/api/characters",
                Map.of("characterName", "玩家没填性别_" + suffix, "raceId", raceId), player),
                "玩家建卡不给 gender");
        assertParamInvalid(post("/api/characters",
                Map.of("characterName", "玩家空白性别_" + suffix, "raceId", raceId, "gender", "   "), player),
                "玩家建卡 gender 为空白串");
    }

    // ==================== 二、默认立绘的解析（契约 §1.3 / §4.2）====================

    /**
     * 契约 §1.3 + §4.2：`人类 × 男` + 不传 `portraitUrl` → 默认立绘，且 `portraitIsDefault = true`。
     *
     * 两个断言必须成对：只验 `portraitUrl` 会让「URL 对了但 `portraitIsDefault` 恒 false」的实现绿
     * （前端于是给默认图标错标"自定义"、把「使用默认图」按钮藏起来）；只验布尔会让
     * 「`portraitUrl` 留 null」的实现绿（前端画不出图）。
     */
    @Test
    void defaultPortraitForHumanMaleIsResolved() {
        String shop = createShopAndLogin("it_b63p_hm_" + suffix);

        Map<String, Object> body = createNpcOk(shop, "人类男_" + suffix, adminAndRace("人类"), "M");

        assertThat(body.get("portraitUrl")).as("人类 × 男 → 对应默认立绘文件（§1.3）").isEqualTo(HUMAN_MALE);
        assertThat(body.get("portraitIsDefault")).as("没传 portraitUrl → true").isEqualTo(true);
    }

    /**
     * 契约 §1.3：另外两个种族 × 性别组合各自映射到自己的文件名。
     *
     * 换成两个**不同**的种族与**不同**的性别（精灵 × 女、矮人 × 男），
     * 是为了让「种族键」与「性别后缀」两个维度都被交叉验证到：只测人类 × 男的话，
     * 一个把 `raceKey` 写死成 `human`、或把性别后缀写死成 `male` 的实现也能绿。
     */
    @Test
    void defaultPortraitFollowsRaceAndGenderCombination() {
        String shop = createShopAndLogin("it_b63p_combo_" + suffix);

        assertThat(createNpcOk(shop, "精灵女_" + suffix, adminAndRace("精灵"), "F").get("portraitUrl"))
                .as("精灵 × 女 → portrait-elf-female.png").isEqualTo(ELF_FEMALE);
        assertThat(createNpcOk(shop, "矮人男_" + suffix, adminAndRace("矮人"), "M").get("portraitUrl"))
                .as("矮人 × 男 → portrait-dwarf-male.png").isEqualTo(DWARF_MALE);
    }

    /**
     * 契约 §1.3：性别 `U`（字典 `GENDER` 的三态之一）→ 兜底图。
     *
     * `U` 是**合法**的性别取值（不是非法输入），所以建卡必须成功、只是立绘走兜底——
     * 与「性别必填」那条不冲突：必填管"有没有填"，兜底管"填的是不是 M / F"。
     * 若实现把 `U` 当成非法值拒掉，这条会红在 400 上；若实现拼出 `portrait-human-U.png`
     * （一个不存在的文件），这条会红在文件名上——后者更隐蔽，因为前端只会显示一个破图。
     */
    @Test
    void genderUsesGenericPortraitWhenGenderIsUnknown() {
        String shop = createShopAndLogin("it_b63p_u_" + suffix);

        Map<String, Object> body = createNpcOk(shop, "未知性别_" + suffix, adminAndRace("人类"), "U");

        assertThat(body.get("portraitUrl")).as("性别 U 不在 {M, F} → 兜底图（§1.3）").isEqualTo(GENERIC_PORTRAIT);
        assertThat(body.get("portraitIsDefault")).as("仍是用默认立绘").isEqualTo(true);
    }

    /**
     * 契约 §1.3 的**已声明效力边界**：种族名映射只认 `人类 / 精灵 / 矮人`，其它种族 → 兜底图。
     *
     * 这条把契约里那句「未知 → generic」从注释变成判据。它防的是一种"看起来很合理"的加码：
     * 有人为了"支持更多种族"去改成按 `raceId` 哈希、或按名字模糊匹配（比如「兽人」里含「人」）。
     * 那样做会让同一个种族在不同卡上可能拿到不同图（哈希）或撞到人类（模糊匹配），
     * 而契约的口径是**明确的三条白名单**——多出来的种族**有意**走兜底，不猜。
     *
     * 「兽人」是刻意选的：它是真实跑团里常见、且**名字里含「人」**，能同时压住模糊匹配这条退化。
     */
    @Test
    void unknownRaceNameFallsBackToGenericPortrait() {
        String shop = createShopAndLogin("it_b63p_orc_" + suffix);
        String orcRaceId = adminAndRace("兽人");

        Map<String, Object> body = createNpcOk(shop, "兽人男_" + suffix, orcRaceId, "M");

        assertThat(body.get("portraitUrl"))
                .as("「兽人」不在 人类/精灵/矮人 三条映射里 → 兜底图（§1.3 效力边界；"
                        + "注意它名字里含「人」，模糊匹配会错撞 portrait-human-male）")
                .isEqualTo(GENERIC_PORTRAIT);
        assertThat(body.get("portraitIsDefault")).isEqualTo(true);
    }

    /**
     * 契约 §1.3 第一条分支：`customUrl` 非空白就直接用，**优先于**种族 / 性别解析。
     *
     * 这条是"优先级"判据，不是"回显"判据——用 `人类 × 男` 建卡（默认图存在）却传一个自定义 URL，
     * 若实现写成"先算默认再覆盖"或"只在默认算不出来时才用自定义"，结果可能仍是回显但布尔错。
     * 所以两个断言一起给：URL 原样、`portraitIsDefault = false`。
     */
    @Test
    void customPortraitTakesPrecedenceOverDefault() {
        String shop = createShopAndLogin("it_b63p_custom_" + suffix);
        String customUrl = "/api/assets/uploads/0123456789abcdef0123456789abcdef";

        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("characterName", "自定义立绘_" + suffix);
        createBody.put("gender", "M");
        createBody.put("raceId", adminAndRace("人类"));
        createBody.put("portraitUrl", customUrl);
        ResponseEntity<Map> created = post("/api/npc-characters", createBody, shop);
        assertThat(created.getStatusCode()).as("带 portraitUrl 建卡应当成功：%s", created.getBody())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> body = data(created);
        assertThat(body.get("portraitUrl")).as("自定义立绘原样回显（§1.3 第一分支优先）").isEqualTo(customUrl);
        assertThat(body.get("portraitIsDefault")).as("用了自定义图 → false").isEqualTo(false);
    }

    /**
     * 契约 §4.3：**默认立绘只在读侧解析**——`T_CHARACTER.portrait_url` 仍然是空。
     *
     * 这条单独成一条判据，因为它是 §4.3 的全部要点，而且是**唯一一条靠响应看不出来的**：
     * 响应里 `portraitUrl` 一定是对的（无论默认值来自读侧解析还是来自建卡时写库）。
     * 只有直接查库才分得出来。写库的后果具体是：以后把默认立绘换成新素材，
     * **所有历史卡都还挂着旧文件名**——而这种退化在部署后好几个月才会有人发现。
     */
    @Test
    void defaultPortraitIsResolvedOnReadNotWrittenToDatabase() {
        String shop = createShopAndLogin("it_b63p_ro_" + suffix);

        Map<String, Object> body = createNpcOk(shop, "读侧解析_" + suffix, adminAndRace("精灵"), "F");
        String characterId = body.get("characterId").toString();
        assertThat(body.get("portraitUrl")).as("响应里是生效值").isEqualTo(ELF_FEMALE);

        assertThat(jdbc.queryForObject(
                "select portrait_url from public.t_character where character_id = ?", String.class, characterId))
                .as("库里必须仍是「用户填了什么」（这里是没填 → null），不能把默认值落库（§4.3）")
                .isNull();

        // 再读一次详情：读侧解析对**每一次读**都成立，不是只在建卡响应里补一次
        assertThat(data(get("/api/npc-characters/" + characterId, shop)).get("portraitUrl"))
                .as("详情页读口同样给出默认立绘").isEqualTo(ELF_FEMALE);
    }

    // ==================== 三、改卡不强制重填（契约 §4.1 末句）====================

    /**
     * 契约 §4.1 末句：**PUT 不变**——`raceId` / `gender` / `portraitUrl` 都可选，只改非空项。
     *
     * 这条是"必填"的反向守卫，也是最容易被顺手破坏的地方：把 `@NotBlank` 加到
     * `CreateNpcCharacterRequest` 上时，若复制粘贴到 `UpdateNpcCharacterRequest`，
     * 所有**改卡**都会开始要求重填种族与性别——前端编辑弹窗里只要改个名字就会被拒。
     * 所以这里只传 `characterName`，并断言其余三项**保持原值**（不是被清空、也不是被重置成默认）。
     *
     * `portraitUrl` 这一项的期望值特意用自定义 URL：若实现把"改卡时没传 portraitUrl"
     * 理解成"回到默认立绘"，这里会红——那会让用户点一下改名就丢掉自己上传的立绘。
     */
    @Test
    void updateDoesNotRequireRaceOrGenderAndKeepsExistingValues() {
        String shop = createShopAndLogin("it_b63p_upd_" + suffix);
        String raceId = adminAndRace("矮人");
        String customPortrait = "/api/assets/uploads/ffffffffffffffffffffffffffffffff";

        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("characterName", "改名前_" + suffix);
        createBody.put("gender", "F");
        createBody.put("raceId", raceId);
        createBody.put("portraitUrl", customPortrait);
        ResponseEntity<Map> created = post("/api/npc-characters", createBody, shop);
        assertThat(created.getStatusCode()).as("建卡应当成功：%s", created.getBody()).isEqualTo(HttpStatus.OK);
        String characterId = data(created).get("characterId").toString();

        // 只传 characterName：raceId / gender / portraitUrl 一起都不传
        ResponseEntity<Map> updated = put("/api/npc-characters/" + characterId,
                Map.of("characterName", "改名后_" + suffix), shop);
        assertThat(updated.getStatusCode())
                .as("改卡不得要求重填 raceId / gender（@NotBlank 不能漏到 Update 请求上）：%s",
                        updated.getBody())
                .isEqualTo(HttpStatus.OK);

        Map<String, Object> body = data(updated);
        assertThat(body.get("characterName")).isEqualTo("改名后_" + suffix);
        assertThat(body.get("raceId")).as("raceId 保持原值（不是被清空）").isEqualTo(raceId);
        assertThat(body.get("gender")).as("gender 保持原值").isEqualTo("F");
        assertThat(body.get("portraitUrl")).as("自定义立绘保持原值——改个名字不该把用户的图换掉")
                .isEqualTo(customPortrait);
        assertThat(body.get("portraitIsDefault")).as("仍然是自定义图").isEqualTo(false);
    }

    // ==================== 四、战役桌面带出立绘（契约 §5）====================

    /**
     * 契约 §5：`GET /api/campaigns/{id}/board` 的 `characters[]` 每项都有 `portraitUrl`（生效值）
     * 与 `portraitIsDefault`（布尔）。
     *
     * 桌面是**唯一一处把角色卡图给到"非卡主"的地方**（店家看玩家的卡、玩家看别人的卡），
     * 所以它必须自己带出生效值——`NpcCharacterView` 的那两个字段在桌面走的是另一份 DTO
     * （`CampaignBoardDtos.CharacterView`），装配点完全不同，漏补就是"卡详情有图、桌面没图"。
     *
     * 判据口径按契约 §5 的最小要求写：每一项都有**非空**的 `portraitUrl`、
     * `portraitIsDefault` 是**布尔**（不是 null、不是字符串）。这里不钉具体是哪个文件——
     * 那张卡的种族 / 性别由夹具决定，钉死文件名就把"桌面立绘"与"默认立绘映射"两件事混成一条了
     * （后者已由本类上半部分单独覆盖）。
     */
    @Test
    void campaignBoardCharactersCarryPortraitFields() {
        World world = newWorld("立绘桌面_" + suffix);

        Map<String, Object> board = data(get("/api/campaigns/" + world.campaignId() + "/board", world.token()));

        @SuppressWarnings("unchecked")
        List<Map<String, Object>> characters = (List<Map<String, Object>>) board.get("characters");
        assertThat(characters).as("战役里刚放进去的那张 NPC 卡应当出现在桌面上").isNotEmpty();

        assertThat(characters).allSatisfy(row -> {
            assertThat(row.get("portraitUrl"))
                    .as("桌面每一项都必须有生效立绘地址（§5：桌面只需要能画）：%s", row)
                    .isNotNull();
            assertThat(String.valueOf(row.get("portraitUrl")))
                    .as("生效值是 URL 形态，不是空串：%s", row)
                    .isNotBlank();
            assertThat(row.get("portraitIsDefault"))
                    .as("portraitIsDefault 必须是布尔（不是 null / 字符串）：%s", row)
                    .isInstanceOf(Boolean.class);
        });
    }

    // ==================== 辅助：账号与种族 ====================

    /** 当前类的管理员令牌（懒建）。 */
    private String adminToken;

    /**
     * 造（或复用）一个**管理员**，用它建一个指定名字的种族，返回 `raceId`。
     *
     * 为什么自己写而不等基座：`POST /api/races` 的写入口是**管理员**，而本类的建卡判据需要
     * 真实的「人类 / 精灵 / 矮人」（§1.3 的映射键就是名字）——不能像别的类那样随便插一条
     * `it_race_xxx` 了事。**不依赖**基类是否新增了 `createAdminAndLogin`：这里直接用
     * 一直都在的 {@code createUserAndLogin(name, Roles.ADMIN)}，免得本类与另一处改动互相等。
     *
     * 按名复用：`T_RACE` 没有唯一约束，重复建会插出同名多行（映射按名走，功能上不坏，
     * 但会污染共享库）。所以先 `GET /api/races` 找同名项，找到就用。
     */
    private String adminAndRace(String raceName) {
        if (adminToken == null) {
            adminToken = createUserAndLogin("it_b63p_admin_" + suffix, Roles.ADMIN);
        }
        // 复用已存在的同名种族（演示种子也会建「人类 / 精灵 / 矮人」，本机 demo 关闭时则没有）
        for (Map<String, Object> race : dataList(get("/api/races", adminToken))) {
            if (raceName.equals(race.get("raceName"))) {
                return race.get("raceId").toString();
            }
        }
        ResponseEntity<Map> created = post("/api/races",
                Map.of("raceName", raceName, "raceDesc", "批次 63 判据夹具"), adminToken);
        assertThat(created.getStatusCode()).as("管理员建种族「%s」应当成功：%s", raceName, created.getBody())
                .isEqualTo(HttpStatus.OK);
        return data(created).get("raceId").toString();
    }

    // ==================== 辅助：建卡与断言 ====================

    /** 建一张 NPC 卡并断言 200，返回响应 `data`。 */
    private Map<String, Object> createNpcOk(String token, String name, String raceId, String gender) {
        ResponseEntity<Map> resp = post("/api/npc-characters",
                Map.of("characterName", name, "raceId", raceId, "gender", gender), token);
        assertThat(resp.getStatusCode()).as("建卡应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        return data(resp);
    }

    /** 必填缺失 / 空白：必须是 `400 / 40000`。 */
    private void assertParamInvalid(ResponseEntity<Map> resp, String why) {
        assertThat(resp.getStatusCode()).as("%s 应为 400（不是 404——404 说明空白串被当成「填了」），body %s",
                why, resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody()).as("%s：错误也要走统一响应包装", why).isNotNull();
        assertThat(resp.getBody().get("code")).as("%s：code 应为 40000", why)
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ==================== 辅助：最小战役（搭法照 CampaignCharacterFlowTest）====================

    /** 一个「店家 + 已发布且已上架的剧本 + 一个未结束战役」。形状与 `CampaignCharacterFlowTest.World` 同源（只用得到的字段）。 */
    private record World(String token, String campaignId) {
    }

    /**
     * 搭一个**最小的**战役：建剧本 → 发一章 → 发剧本 → 建书架 → 上架 → 建战役 → 放一张 NPC 卡。
     *
     * 这套搭法是**照 `CampaignCharacterFlowTest` 的 `newWorld` / `shelveNewScenario` / `createCampaign`
     * 抄的口径**（那三个方法是 `private`，跨类调不到；照搬它的调用顺序，而不是另发明一套
     * 用 JdbcTemplate 直接插数据的捷径）。理由：本批要验的是**读侧装配**（桌面立绘），
     * 而契约 §5 的字段只有走真实的建战役 / 加卡写路径才落在同一个数据形状上；
     * 直接插表会把"加卡时服务端定状态"这条逻辑跳过去，桌面可能拿不到那条角色行。
     *
     * 刻意**不建地图、不建场次、不打战斗**：`CampaignBoardService#board` 在没有进度章节时
     * `mapId` 为 null、`cells` / `buildings` 为空，但 `characters` 照常装配
     * （`charactersOf` 不依赖 map）——桌面立绘判据只需要这一条链路，多造地图 / 场次
     * 只是把夹具拖长，还会引入「地图不得与章节重复」一类的无关失败点。
     */
    private World newWorld(String campaignName) {
        String token = createShopAndLogin("it_b63p_shop_" + suffix);

        // 1. 剧本 + 一章（批次 27 契约 §34.2：剧本发布前置 = 章节全部已发布）
        String scenarioId = data(post("/api/scenarios",
                Map.of("scenarioName", "立绘剧本_" + suffix, "scenarioSummary", "自动化测试"), token))
                .get("scenarioId").toString();
        String chapterId = data(post("/api/scenarios/" + scenarioId + "/chapters",
                Map.of("chapterNo", 1, "chapterName", "第一章", "chapterContent", "正文"), token))
                .get("chapterId").toString();
        post("/api/chapters/" + chapterId + "/publish", null, token);
        post("/api/scenarios/" + scenarioId + "/publish", null, token);

        // 2. 书架 + 上架（开团前置：剧本必须在启用书架上架）
        String bookshelfId = data(post("/api/bookshelves",
                Map.of("bookshelfName", "立绘书架_" + suffix), token)).get("bookshelfId").toString();
        post("/api/bookshelves/" + bookshelfId + "/scenarios", Map.of("scenarioId", scenarioId), token);

        // 3. 战役
        ResponseEntity<Map> created = post("/api/campaigns",
                Map.of("campaignName", campaignName, "scenarioId", scenarioId), token);
        assertThat(created.getStatusCode()).as("建战役应当成功：%s", created.getBody())
                .isEqualTo(HttpStatus.OK);
        String campaignId = data(created).get("campaignId").toString();

        // 4. 一张 NPC 卡 → 启用 → 放进战役（加卡要求卡自身已启用，见 CampaignCharacterService 的 R4）
        String characterId = createNpcOk(token, "桌面立绘卡_" + suffix, adminAndRace("人类"), "M")
                .get("characterId").toString();
        post("/api/npc-characters/" + characterId + "/enable", null, token);
        ResponseEntity<Map> added = post("/api/campaigns/" + campaignId + "/characters",
                Map.of("characterId", characterId), token);
        assertThat(added.getStatusCode()).as("把卡放进战役应当成功：%s", added.getBody())
                .isEqualTo(HttpStatus.OK);

        return new World(token, campaignId);
    }
}
