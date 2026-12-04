package com.flyfish.prd.character;

import com.flyfish.prd.asset.DefaultAssets;

import java.time.LocalDateTime;

/**
 * 角色卡的传输对象（NPC 与玩家卡）。
 *
 * 与 {@code ScenarioDtos} / {@code ShelfDtos} 同一条纪律：
 * **入参里没有 `userId`、没有 `characterKind`、也没有 `status`**——
 * 卡主、类别、状态由服务端决定，绝不让调用方声明（校验第 8 条从根上断掉）。
 *
 * 出参是**身份类 12 项 + 数值 17 项 + 派生 3 项**（契约 §25.4；派生 3 项 §45.3）。契约 §28（D35，§28.2）起，
 * 玩家卡与 NPC 卡共用**同一条**数值规则：建卡请求**给了数值就填，没给仍 `null`**——
 * 不带数值的旧请求行为一字不变。请求**入参**里仍然没有 `max_*` 与资源点当前值——
 * 那是服务端推导的（§25.2 末段）。
 *
 * 请求 record 两个前缀**各有一套**（`CreateNpcCharacterRequest` / `CreatePlayerCharacterRequest` …）：
 * 请求体是**每个端点自己的契约**（§5 与 §14.2 是两个契约，今天字段恰好一样，将来可能分叉）。
 * 但**出参共用一个视图** {@link NpcCharacterView}——见它的注释。
 */
public final class CharacterDtos {

    private CharacterDtos() {
    }

    // ---------- NPC 角色卡（§5）----------

    /**
     * 建 NPC 卡（契约 §5 + §25.2）。
     *
     * 身份类 6 项之外，（契约 §25）新增**可选**数值输入：等级 + 五项属性；
     * （批次 97 / 契约 §90.1）再新增可选的**职业等级** `professionLevel`。
     * 注意这里**没有** `max_*`、也没有三种资源点的当前值——契约 §25.2 明说
     * 「客户端不得提交上限与当前值」，它们由服务端按 §25.3 推导。
     *
     * 七项都不挂 Bean Validation：等级为负 / 职业等级为负 / 无职业给职业等级 / 属性只给一部分 /
     * 属性为负都报 `40000`，而「哪一条先判」是契约 §25.2 + §90.1 的**顺序**要求（1→9），
     * 交给 `@Min` 会把顺序交给框架，报出的 message 也不再是契约里那几句。
     */
    public record CreateNpcCharacterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            /**
             * 性别（契约 §4.1）：**必填**，缺失 / 空白 → `400/40000`。
             *
             * 为什么改必填：默认立绘要按「种族 × 性别」挑图（契约 §1.3），性别为空就永远只能给兜底图，
             * 而那是"没填"还是"不想填"分不出来。字典仍是 `M` / `F` / `U`；**取值合法性不在这里判**
             * （Bean Validation 只管形状：非空即过），`U` 与历史脏值走兜底立绘。
             *
             * <p>（D164 / 契约 §134）必填**按种类**判：`NPC` 仍必填（服务层 `40000`），
             * `FIXED_BUILDING` 可不填（缺省 `U`）。所以注解从字段上撤下，判定移进服务层——
             * 否则一个"种类"开关会让同一条必填规则在两种卡上互相打架。
             */
            @jakarta.validation.constraints.Size(max = 64) String gender,

            /**
             * 种族（契约 §4.1）：**必填**，缺失 / 空白 → `400/40000`。
             *
             * 为什么改必填：同上——默认立绘按种族名挑图。存在性仍是另一件事：
             * 非空但查不到 → `40400`（引用校验第 8 条，`ReferenceValidator`），两条判据不合并。
             *
             * <p>（D164 / 契约 §134）与性别同一条：必填只对 `NPC` 成立，`FIXED_BUILDING` 可空
             * （场景物件没有种族，落 `null` 走兜底立绘）。
             */
            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background,

            Integer level,

            /**
             * 职业等级（批次 97，契约 §90.1）：可选、**不得为负**；**本次请求的 `professionId`
             * 为空 / 空白时不得提交**（无职业不能有职业等级）。
             *
             * <p>为什么不挂 Bean Validation：与等级 / 属性同一条纪律——「哪一条先判」是
             * 契约 §90.1 校验顺序（1→9）的判据，交给 `@Min` 会把顺序与文案交给框架。
             */
            Integer professionLevel,

            Integer strength,

            Integer constitution,

            Integer spirit,

            Integer agility,

            Integer charm,

            /** 残血立绘（D165 / 契约 §135）：生命值低于上限 20% 时用；空 = 默认残血立绘。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitLowUrl,

            /** 死亡立绘（D165 / 契约 §135）：生命值归零时用；空 = 默认死亡立绘。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitDeadUrl,

            /**
             * 角色种类（D164 / 契约 §134）：可选，缺省 `NPC`。
             *
             * <p>只收 `NPC` / `FIXED_BUILDING` 两个码值，其它值 → `40000`（服务层判，
             * 不挂 Bean Validation：码值校验要给出契约里那句人话）。
             */
            String characterKind) {

        /** 把请求里的数值 7 项打包给服务层（服务层只认这个值对象，不认 DTO）。 */
        public CharacterNumbers numbers() {
            return new CharacterNumbers(level, professionLevel,
                    strength, constitution, spirit, agility, charm);
        }
    }

    /**
     * 建卡时的数值输入（契约 §25.2 / §28.2；批次 97 / §90.1 起增加 `professionLevel`）。
     * **七项全可空**，`null` 表示"这次没给"；七项全空就是旧请求，服务层一个字符都不写
     * （所以不需要额外常量）。
     *
     * 放在这里而不是散成 7 个方法参数：`CharacterService.create` / `createPlayer` 的签名已经很长，
     * 再摊开 7 个 Integer 之后「哪一项是体质、哪一项是精神」就只能靠顺序，
     * 而这两项在字段名上只差一个字母。
     *
     * <p>**玩家卡**（`POST /api/characters`）的请求 record 里没有 `professionLevel`
     * （职业固定「无职业」、等级固定 1，契约 §80.1），所以玩家卡这条路传 `null`——
     * 「无职业不能有职业等级」的判据因此在玩家卡上恒不触发。
     */
    public record CharacterNumbers(
            Integer level,
            /**
             * 职业等级（批次 97，契约 §90.1）：`null` = 这次没给。
             *
             * <p>组件位置在 `level` 之后，是为了让「等级 → 职业等级」这一对语义相邻：
             * 两者都是「阶」而不是「值」，且都影响属性点额度 / 上限公式。
             */
            Integer professionLevel,
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm) {

        /** 五项属性给了几项——契约 §25.2 第 2 条要判「只给一部分」。 */
        public int attributeCount() {
            int count = 0;
            if (strength != null) {
                count++;
            }
            if (constitution != null) {
                count++;
            }
            if (spirit != null) {
                count++;
            }
            if (agility != null) {
                count++;
            }
            if (charm != null) {
                count++;
            }
            return count;
        }

        /**
         * 换一个**等级**、其余数值不变（批次 83 / D104，契约 §80.1 / 业务规则 §36 R2）。
         *
         * 玩家卡建卡要把等级强制成 1、同时**保留请求里的五属性**——写在这里而不是让控制器
         * 手搓 `new CharacterNumbers(...)`（7 个参数只差一个字母，顺序写错编译器不会报）。
         *
         * <p>职业等级**原样带过**（玩家卡这条路上它恒为 `null`：请求 record 里没有这一项）。
         */
        public CharacterNumbers withLevel(Integer level) {
            return new CharacterNumbers(level, professionLevel,
                    strength, constitution, spirit, agility, charm);
        }
    }

    /**
     * **改卡时的数值输入**（批次 95，契约 §88.1 / 业务规则 §40 R1）。
     *
     * <p>7 项全可空，「`null`」= 这次不改：与身份类字段同一个「只改非空项」语义
     * （§88.1：传 `null` 与没传同义）。五项属性**同给同省**——只给一部分由服务层判 `40000`。
     *
     * <p>为什么单独一个值对象、而不是往 {@code update} 上再加 7 个 `Integer` 参数：
     * 与 {@link CharacterNumbers} 同一条理由（五项属性里"体质 / 精神"只差一个字，
     * 摊成参数只能靠顺序），并且让**玩家卡入口**在类型上就不可能带数值——
     * 玩家卡的请求 record 里没有这 7 项，它走的是不带本值对象的重载。
     */
    public record CharacterNumericPatch(
            Integer level,
            Integer professionLevel,
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm) {

        /** 本次是否带了任何数值；`false` = 纯身份类字段修改（走旧路径，行为一字不变）。 */
        public boolean hasAny() {
            return level != null || professionLevel != null || attributeCount() > 0;
        }

        /** 五项属性给了几项——契约 §88.1 第 4 条要判「只给一部分」。 */
        public int attributeCount() {
            int count = 0;
            if (strength != null) {
                count++;
            }
            if (constitution != null) {
                count++;
            }
            if (spirit != null) {
                count++;
            }
            if (agility != null) {
                count++;
            }
            if (charm != null) {
                count++;
            }
            return count;
        }
    }

    /**
     * 改 NPC 卡。**只改非空项**（口径见契约 §5.1）：没传的字段保持原样，
     * 所以这个 record 里没有 `@NotBlank`——名字为空表示"不改名字"，不是"把名字清空"。
     *
     * <p>（批次 95，契约 §88.1 / 业务规则 §40 R1）在身份类 6 项之后新增**7 个可选数值字段**：
     * `level` / `professionLevel` / 五项属性。与建卡请求同一条纪律——**不挂 Bean Validation**：
     * 「哪一条先判」是契约 §88.1 的**顺序**要求（1→8），交给 `@Min` 会把顺序交给框架。
     * 玩家卡的改卡请求 {@link UpdatePlayerCharacterRequest} **仍然一个字都不收**（§88.1 效力边界）。
     */
    public record UpdateNpcCharacterRequest(
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            @jakarta.validation.constraints.Size(max = 64) String gender,

            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background,

            /** 等级（契约 §88.1）：可选、不得为负；未传 = 不改。 */
            Integer level,

            /** 职业等级（契约 §88.1）：可选、不得为负；**无职业时不得提交**。 */
            Integer professionLevel,

            /** 五项属性（契约 §88.1）：**同给同省**，含义是「最终值（含种族值）」。 */
            Integer strength,

            Integer constitution,

            Integer spirit,

            Integer agility,

            Integer charm,

            /** 残血立绘（D165 / 契约 §135）：空串 = 清空回默认；未传 = 不改。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitLowUrl,

            /** 死亡立绘（D165 / 契约 §135）：空串 = 清空回默认；未传 = 不改。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitDeadUrl) {

        /** 把请求里的数值 7 项打包给服务层（服务层只认值对象，不认 DTO）。 */
        public CharacterNumericPatch numericPatch() {
            return new CharacterNumericPatch(level, professionLevel,
                    strength, constitution, spirit, agility, charm);
        }
    }

    /** 转让（Q-45）：`toUserId` 是接收方的用户ID，**必须是店家账号**，转让即刻生效。 */
    public record TransferNpcCharacterRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    // ---------- 玩家角色卡（§14.2）----------

    /**
     * 建玩家卡（契约 §14.2；契约 §28D35 起支持可选数值输入，§28.2）。
     *
     * 字段与 NPC 的建卡请求**一样是身份类 6 项 + 可选数值 6 项**——没有 `characterKind`、没有 `userId`：
     * 类别由端点决定（这个前缀恒 `PLAYER`），卡主是当前登录者。
     *
     * 数值 6 项（等级 + 五属性）与 NPC 那套**字段名、约束、校验顺序完全一致**（契约 §25.2 / §28.2），
     * 所以同样不挂 Bean Validation：顺序（1→2→3→4→5）是契约判据、错误 message 也是契约里的句子，
     * 交给框架就把顺序与文案交给了框架。`max_*` 与资源点当前值仍然没有——服务端推导（§25.3）。
     *
     * <p>（批次 97 / 契约 §90.1 末段）**刻意没有** `professionLevel`：玩家卡职业固定「无职业」、
     * 等级固定 1，服务端走 `numbers().withLevel(1)` 时职业等级传 `null`。
     */
    public record CreatePlayerCharacterRequest(
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            /**
             * 性别（契约 §4.1）：**必填**，规则与 NPC 建卡**逐字相同**（见
             * {@link CreateNpcCharacterRequest#gender}）——两类卡共用同一份默认立绘解析，
             * 所以「必填」也只能是同一条口径。
             */
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 64) String gender,

            /** 种族（契约 §4.1）：**必填**，规则与 NPC 建卡**逐字相同**。 */
            @jakarta.validation.constraints.NotBlank
            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background,

            Integer level,

            Integer strength,

            Integer constitution,

            Integer spirit,

            Integer agility,

            Integer charm,

            /** 残血立绘（D165 / 契约 §135）：空 = 用默认残血立绘。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitLowUrl,

            /** 死亡立绘（D165 / 契约 §135）：空 = 用默认死亡立绘。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitDeadUrl) {

        /**
         * 把请求里的数值 6 项打包给服务层（服务层只认这个值对象，不认 DTO）。
         *
         * <p>**职业等级传 `null`**：玩家卡请求里没有这个字段（职业固定「无职业」，契约 §90.1 末段 /
         * §80.1 R2），所以 `CharacterNumbers#professionLevel` 恒为空，
         * 「无职业不能给职业等级」的判据在玩家卡这条路线上恒不触发。
         */
        public CharacterNumbers numbers() {
            return new CharacterNumbers(level, null,
                    strength, constitution, spirit, agility, charm);
        }
    }

    /** 改玩家卡：同 NPC 的「只改非空项」。**刻意不接收任何数值字段**（Q-04/05/06/08）。 */
    public record UpdatePlayerCharacterRequest(
            @jakarta.validation.constraints.Size(max = 200) String characterName,

            @jakarta.validation.constraints.Size(max = 64) String gender,

            @jakarta.validation.constraints.Size(max = 32) String raceId,

            @jakarta.validation.constraints.Size(max = 32) String professionId,

            @jakarta.validation.constraints.Size(max = 500) String portraitUrl,

            /** 残血立绘（D165 / 契约 §135）：空串 = 清空回默认；未传 = 不改。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitLowUrl,

            /** 死亡立绘（D165 / 契约 §135）：空串 = 清空回默认；未传 = 不改。 */
            @jakarta.validation.constraints.Size(max = 500) String portraitDeadUrl,

            @jakarta.validation.constraints.Size(max = 2000) String background) {
    }

    /** 转让玩家卡（§14.2）：`toUserId` **必须是玩家账号**，转给自己 → 40000。 */
    public record TransferPlayerCharacterRequest(
            @jakarta.validation.constraints.NotBlank String toUserId) {
    }

    // ---------- 出参（两类卡共用）----------

    /**
     * 角色卡视图：**NPC 与玩家卡共用同一份字段定义**——身份类 12 项 + 数值 17 项 + 派生 3 项
     * （契约 §5.2 / §14.2 / §25.4；派生 3 项 §45.3）。
     *
     * 名字里的 `Npc` 是历史原因（§5 先落地），**不是"只能给 NPC 用"**：玩家卡接口直接复用它。
     * 为什么不分两个 record：一旦复制成两份，迟早有一份被人加上 `level`、另一份没加，
     * 于是同一个「角色卡」在两个端点上的形状悄悄分叉。共用之后，「两类卡建卡都是给了就填、
     * 没给仍 `null`」（§25.4 / §28.2）就是**同一条代码路径**的自然结果，而不是两份代码的约定。
     *
     * <p>（批次 95，契约 §88.2 第 1 条）**数值读出 NULL 一律按 0**：上面那句「没给仍 `null`」
     * 说的是**列**（写入路径不变，仍在库），视图一侧 18 个数值字段与 3 个派生字段一律给 0；
     * 唯一例外是 `actionPoint`（NULL 按上限读，见下）。
     *
     * 数值 17 项的顺序与契约 §25.4 一致：等级 / 职业等级 / 经验 / 职业经验 / 五属性 /
     * 生命（当前 + 上限）/ 精神（当前 + 上限）/ 体力（当前 + 上限）/ 心灵点 / 职业点。
     *
     * 派生 3 项（契约 §45，**只读、不落库**）追加在末尾：`attrCap` / `expToNextLevel` /
     * `professionExpToNextLevel`。前两项由等级直接算；第三项要读职业曲线表，所以装配时必须走
     * {@code CharacterService#viewOf}（**不要在控制器里直接调 {@link #of}**）。
     *
     * <p>（批次 86，契约 §83.3）末尾再追加**行动点 2 项**：`actionPoint`（当前；NULL 列按上限读）
     * 与 `actionPointCap`（上限，推导值不落库）。上限的唯一公式实现在
     * {@code CharacterProgressService#actionPointCapOf}，由 `viewOf` 算好传进来。
     *
     * <p>（批次 96，契约 §89.3；批次 105 起改公式）再追加**心灵点上限 1 项**：`maxMindPoint`（推导值不建列，恒非空 ≥ 0）。
     * 唯一公式实现在 {@code CharacterCapService#mindCapOf}，同样由 `viewOf` 算好传进来。
     *
     * <p>（批次 98）末尾再追加**职业点上限 1 项**：`maxProfessionPoint`（推导值不建列，恒非空；
     * 批次 121 起公式 = `floor(max(0, 职业等级) / 10) + 1`，下限 **1**）。
     * 唯一公式实现在 {@code CharacterCapService#professionCapOf}；加它是因为角色卡详情要显示
     * 「职业点 当前 / 上限」——之前界面只有当前值，看不出「还能发多少」。
     */
    public record NpcCharacterView(
            String characterId,
            String userId,
            String characterKind,
            String characterName,
            String gender,
            String raceId,
            String professionId,
            /**
             * 立绘**生效值**（契约 §4.2）：自定义立绘，或者服务端按「种族 × 性别」补上的
             * 默认立绘地址。**永不为 `null`**。
             *
             * 为什么是读侧解析而不是建卡时写进列：列里存的必须仍是「用户填了什么」，
             * 否则以后换一套默认立绘，历史卡不会跟着变（契约 §4.3）——那就不是"默认"了。
             */
            String portraitUrl,
            /** `true` = 这张卡**没有**自定义立绘，`portraitUrl` 是默认图（契约 §4.2）。 */
            boolean portraitIsDefault,
            /**
             * 残血立绘**生效值**（D165 / 契约 §135）：有自定义用自定义，否则用默认残血立绘。
             * **永不为 null**（与 {@link #portraitUrl} 同一读侧解析纪律）。
             */
            String portraitLowUrl,
            /** `true` = 这张卡没有自定义残血立绘，上面是默认图。 */
            boolean portraitLowIsDefault,
            /** 死亡立绘**生效值**（D165 / 契约 §135）；规则同残血。 */
            String portraitDeadUrl,
            /** `true` = 这张卡没有自定义死亡立绘，上面是默认图。 */
            boolean portraitDeadIsDefault,
            String background,
            String status,
            LocalDateTime createdAt,
            LocalDateTime updatedAt,
            /**
             * **视野距离**（D167 / 契约 §140.1；业务规则 §84 R1）：缺省 5、空按 5。
             * **只读**：建卡不填、详情页只展示不给编辑控件、MCP 不暴露。
             */
            Integer visionRange,
            Integer level,
            Integer professionLevel,
            Integer exp,
            Integer professionExp,
            Integer strength,
            Integer constitution,
            Integer spirit,
            Integer agility,
            Integer charm,
            Integer healthPoint,
            Integer maxHealthPoint,
            Integer spiritPoint,
            Integer maxSpiritPoint,
            Integer staminaPoint,
            Integer maxStaminaPoint,
            Integer mindPoint,
            Integer professionPoint,
            Integer attrCap,
            Integer expToNextLevel,
            Integer professionExpToNextLevel,
            /**
             * 当前行动点（批次 86，契约 §83.3 / 业务规则 §39）：**NULL 列按上限读**（历史卡 /
             * 未初始化 = 满值，不是 0），所以这一项**恒非空**。
             */
            Integer actionPoint,
            /**
             * 行动点上限（**推导值、不落库**，恒非空）：
             * `floor(等级 / 10) + floor(职业等级 / 10) + 1`（等级 NULL 按 0、职业等级 NULL / 无职业按 0；
             * 批次 95 / 契约 §88.2 第 3 条把等级空值读法由 1 改为 0）。
             */
            Integer actionPointCap,
            /**
             * 心灵点上限（批次 96，契约 §89 / 业务规则 §41 R3；批次 105 起改公式）：**推导值、不建列**，恒非空 ≥ 0：
             * `floor(max(0, 等级) / 10)`（等级 NULL / 负按 0 → 上限 0；**0 就是 0**，不表示「无上限」）。
             *
             * <p>唯一公式实现在 {@code CharacterCapService#mindCapOf}，由
             * {@code CharacterService#viewOf} 算好传进来（DTO 不碰数据库，保持纯形状）。
             */
            Integer maxMindPoint,
            /**
             * 职业点上限（**推导值、不落库**，恒非空，下限 **1**）：
             * `floor(max(0, 职业等级) / 10) + 1`（批次 121 用户口径修订；业务规则 **§4.2 / Q-09**）。
             * **入参是职业等级，不是角色等级**；职业等级 NULL / 负按 **0** → 上限 1。
             *
             * <p>唯一公式实现在 {@code CharacterCapService#professionCapOf}，由
             * {@code CharacterService#viewOf} 算好传进来——DTO 不碰数据库，保持纯形状。
             * （2026-11-13 用户要求角色卡详情显示「职业点 当前 / 上限」，本项就是上限来源。）
             */
            Integer maxProfessionPoint,
            /**
             * **这张玩家卡是否被战役锁住**（D122 第二部分 / 契约 §91.9，2026-11-14）：
             * `true` = 该卡在**未结束战役**（`PREPARING` / `ONGOING`）里有一行 ACTIVE。
             *
             * <p>前端据此禁用「我的角色卡」的 **编辑（立绘）/ 物品 / 天赋·技能** 入口，并显示「战役中」
             * 标记；真正拒绝的是服务端（`40960`），字段只用于「点不出必然失败的操作」。
             * **NPC 卡恒 `false`**（店家 / 管理员不受限，本批也不给 NPC 卡加这个锁）。
             */
            boolean campaignLocked,
            /**
             * **未分配属性点**（批次 106，契约 §98.1-a）：`T_CHARACTER.attr_point` 的读侧值，
             * **NULL 按 0**（与 §88.2 第 1 条同一读法：积在列里、视图给 0）。
             *
             * <p>为什么加它：玩家卡详情页要显示「未分配属性点 N」并据此决定「确定加点」能不能点，
             * 否则每张卡都要再问一次其它接口。它是**列值的直读**，不是推导值——
             * 发放规则（每升 1 级 +5）的唯一实现在 {@code CharacterProgressService}。
             */
            Integer attrPoint,
            /**
             * **角色轨现在能否升级**（批次 106，契约 §98.1-a）：`exp ≥ 累计门槛` → `true`。
             * **恒非 null**（不可升是 `false`，不是 null）。
             *
             * <p>唯一实现在 {@code CharacterProgressService#roleLevelUpAvailable(exp, level)}——
             * 与战役桌面 `/board` 的 `roleLevelUpAvailable` **同一个方法**（禁止第二份门槛公式）。
             * 前端据它决定详情页「升级」按钮是否可点；真正拒绝的仍是服务端（`40958`）。
             */
            Boolean roleLevelUpAvailable) {

        /**
         * 装配视图（契约 §45.3；体力两项契约 §60.1 第 2 条；立绘两项 §4.2；
         * **数值空值按 0 见批次 95 / 契约 §88.2 第 1 条**）。
         *
         * 两个由等级直接算的派生字段在这里算；`professionExpToNextLevel`、两项**推导体力**、
         * 以及**立绘解析要用的种族名**都由调用方（{@code CharacterService#viewOf}）算好传进来——
         * DTO 不碰数据库，保持它是纯形状。
         *
         * **空值按 0**（§88.2 第 1 条）：数值列与三项派生读出 `null` 一律按 **0**，
         * 「未初始化」与「显式 0」不再区分。唯一例外是 `actionPoint`：它是「满值」语义
         * （NULL 按上限读），本批不动（§88.2 第 1 条的唯一例外）。
         *
         * 体力两项：上限 = `等级 × 2 + 有效敏捷`，是读侧推导值（`max_stamina_point` 只是落点列），
         * 由 `CharacterStaminaStore` 算好传入；当前值由调用方按 §88.2 的口径给
         * （列 NULL → 0，否则取库存值）。
         *
         * `raceName` 是**种族名**（`T_RACE.race_name`），不是 `raceId`：默认立绘按名字挑图
         * （`人类` / `精灵` / `矮人`），而 `raceId` 是随机 32 位、拼出来永远命中不了任何一张图。
         * 种族行缺失 / 已删 → 传 `null`，解析自会落兜底图。
         */
        public static NpcCharacterView of(CharacterEntity entity, String raceName,
                                          Integer professionExpToNextLevel,
                                          Integer staminaPoint, Integer maxStaminaPoint,
                                          Integer actionPointCap, Integer maxMindPoint,
                                          Integer maxProfessionPoint, boolean campaignLocked,
                                          boolean roleLevelUpAvailable) {
            // （批次 95，契约 §88.2）：等级 NULL 按 0；派生两项随之为 0（不再返回 null）
            int levelValue = entity.getLevel() == null ? 0 : Math.max(0, entity.getLevel());
            // 立绘：列里存的是用户填的值，生效值在这里换算（契约 §4.3「只在读侧解析」）
            String customPortraitUrl = entity.getPortraitUrl();
            // （D165 / 契约 §135）：残血 / 死亡两张同一条纪律——空 = 用该状态的默认图。
            String customLowUrl = entity.getPortraitLowUrl();
            String customDeadUrl = entity.getPortraitDeadUrl();
            // （批次 86，契约 §83.3）：NULL 列按上限读——「还没发过点 / 历史卡」一律当满值，不是 0。
            Integer actionPoint = entity.getActionPoint() != null
                    ? entity.getActionPoint() : actionPointCap;
            return new NpcCharacterView(
                    entity.getCharacterId(), entity.getUserId(), entity.getCharacterKind(),
                    entity.getCharacterName(), entity.getGender(), entity.getRaceId(),
                    entity.getProfessionId(),
                    DefaultAssets.portraitUrl(raceName, entity.getGender(), customPortraitUrl),
                    DefaultAssets.isDefaultPortrait(customPortraitUrl),
                    DefaultAssets.isDefaultPortrait(customLowUrl)
                            ? DefaultAssets.lowPortraitUrl() : customLowUrl,
                    DefaultAssets.isDefaultPortrait(customLowUrl),
                    DefaultAssets.isDefaultPortrait(customDeadUrl)
                            ? DefaultAssets.deadPortraitUrl() : customDeadUrl,
                    DefaultAssets.isDefaultPortrait(customDeadUrl),
                    entity.getBackground(),
                    entity.getStatus(), entity.getCreatedAt(), entity.getUpdatedAt(),
                    // （D167 / 契约 §140.1）视野距离：空 / 非正数一律按缺省 5
                    visionRangeOf(entity.getVisionRange()),
                    // 数值 17 项（§88.2 第 1 条）：读出 NULL 一律按 0
                    levelValue, nonNull(entity.getProfessionLevel()),
                    nonNull(entity.getExp()), nonNull(entity.getProfessionExp()),
                    nonNull(entity.getStrength()), nonNull(entity.getConstitution()),
                    nonNull(entity.getSpirit()), nonNull(entity.getAgility()), nonNull(entity.getCharm()),
                    nonNull(entity.getHealthPoint()), nonNull(entity.getMaxHealthPoint()),
                    nonNull(entity.getSpiritPoint()), nonNull(entity.getMaxSpiritPoint()),
                    nonNull(staminaPoint), nonNull(maxStaminaPoint),
                    nonNull(entity.getMindPoint()), nonNull(entity.getProfessionPoint()),
                    // 五项属性共用同一上限 = 等级 × 10；角色轨到下一级 = 100 × 等级（等级已按 0 读）
                    attrCapOf(levelValue), expToNextLevelOf(levelValue),
                    nonNull(professionExpToNextLevel),
                    // （批次 86，契约 §83.3）：当前 / 上限（上限由调用方按唯一公式算好传入）
                    actionPoint, actionPointCap,
                    // （批次 96，契约 §89.3）：心灵点上限（推导值，由 CharacterCapService#mindCapOf 算好传入）
                    maxMindPoint,
                    // （批次 98）：职业点上限（推导值，由 CharacterCapService#professionCapOf 算好传入）
                    maxProfessionPoint,
                    // （批次 99 第二部分）：战役锁（判定在 CharacterCampaignLockService，由 viewOf 传入）
                    campaignLocked,
                    // （批次 106，契约 §98.1-a）：未分配属性点（列直读、NULL 按 0）与角色轨可升布尔
                    //（可升判定唯一实现在 CharacterProgressService#roleLevelUpAvailable，由 viewOf 算好传入）
                    nonNull(entity.getAttrPoint()),
                    roleLevelUpAvailable);
        }

        /** 属性上限 = `等级 × 10`（等级按 0 读；极大等级收敛到 `Integer.MAX_VALUE`）。 */
        private static int attrCapOf(int level) {
            return level > Integer.MAX_VALUE / 10 ? Integer.MAX_VALUE : level * 10;
        }

        /** 角色轨「到下一级所需」= `100 × 等级`（等级按 0 读；极大等级收敛到 `Integer.MAX_VALUE`）。 */
        private static int expToNextLevelOf(int level) {
            return level > Integer.MAX_VALUE / 100 ? Integer.MAX_VALUE : level * 100;
        }

        /** 数值空值按 0（契约 §88.2 第 1 条）。 */
        private static int nonNull(Integer value) {
            return value == null ? 0 : value;
        }

        /** 视野距离归一（D167 / 契约 §140.1）：空 / 非正数按缺省 5。 */
        private static int visionRangeOf(Integer value) {
            return value == null || value <= 0 ? 5 : value;
        }
    }
}
