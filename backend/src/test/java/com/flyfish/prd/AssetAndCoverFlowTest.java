package com.flyfish.prd;

import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.Roles;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.MultipartBodyBuilder;
import org.springframework.web.client.RestClient;

import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Pattern;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 批次 63（契约 §1 资源模块 + §2 剧本封面 + §3 世界观封面）的端到端判据。
 *
 * 这一批新增了一个**对外可观察的新面**：图片仓库。它同时带来三个方向的风险，本类每个方向至少一条判据：
 *
 * 1. **匿名面被撑大**（§1.2）——两张默认图 / 上传图必须能匿名读（`<img>` 标签发不出 `Authorization` 头，
 *    这是刚需），而"加一条 `permitAll`"最容易顺手把业务接口一起放开。所以这里既钉**该放开的读**
 *    （默认图匿名 200），也钉**不该放开的写与业务读**（匿名上传 401、匿名 `/api/scenarios/mine` 401）。
 * 2. **路径可枚举 / 越界读文件**（§1.1 / §1.2）——`{fileName}` 走白名单、`{fileId}` 只认 32 位小写十六进制。
 *    刻意断言 **404 而不是 401 / 500**：401 说明白名单没生效、掉进了鉴权；500 说明名字被直接拼进了
 *    `Files.newInputStream`（这是最危险的一种"绿"，因为它同时把堆栈泄露出去）。
 * 3. **封面的"生效值 vs 库内值"分叉**（§2.2 / §3.2）——`coverUrl` 是**生效值**（永不为 null），
 *    `coverIsDefault` 是"库里有没有自定义"的布尔。两者分开，前端才知道「显示哪张图」与
 *    「按钮该显示'使用默认图'还是'恢复默认'」。判据因此在**列表页也要**验一遍：详情对了、列表漏补字段
 *    是这个项目上真实出现过的退化形态（一个 `View` 两个装配点）。
 *
 * 数据一律用 {@link AbstractApiTest#suffix} 隔离：所有子类共用一个库（`target/it-db/api`），不能假设库是空的。
 * 上传落盘目录由 `app.assets.upload-dir` 决定（缺省 `./data/uploads`，已被 `.gitignore` 覆盖），
 * 所以上传用例**不需要**清理文件：`backend/data/` 本身就是丢弃物。
 */
class AssetAndCoverFlowTest extends AbstractApiTest {

    /** 契约 §1.1 冻结的对外 URL 形态（默认剧本封面）。 */
    private static final String DEFAULT_SCENARIO_COVER = "/api/assets/defaults/scenario-cover.png";

    /** 契约 §1.1：`<fileId>` = 32 位小写十六进制，**不含扩展名、不含路径分隔符**。 */
    private static final Pattern UPLOAD_URL = Pattern.compile("^/api/assets/uploads/[0-9a-f]{32}$");

    /**
     * 1×1 透明 PNG（70 字节）的原始字节。
     *
     * 硬编码而不从 `src/main/resources/assets/defaults/` 读：那条路会让"上传 → 回读"的字节对比
     * **拿被测代码自己的默认图当输入**，一旦默认图被换成别的东西，这条判据就跟着漂。
     * 用一个与项目素材无关的最小合法 PNG，断言才只依赖「上传是否原样存取」这一件事。
     *
     * （`hex(...)` 而不是 base64：Java 标准库里没有 base64 解码到字节数组的一行写法，
     * 而 140 个十六进制字符切成两段字符串字面量不会有编辑器行宽问题。）
     */
    private static final byte[] PNG_1X1 = hex(
            "89504e470d0a1a0a0000000d49484452000000010000000108060000001f15c489000000"
                    + "0d4944415478da63fccfc0500f000485018084a98c210000000049454e44ae426082");

    // ==================== 一、默认图：匿名可读，白名单外一律 404 ====================

    /**
     * 契约 §1.2 第一行：`GET /api/assets/defaults/{fileName}` **匿名**可读，`image/png` + 一天缓存。
     *
     * 为什么断言 `> 1000` 字节而不是比对一个固定值：这条防的退化是「返回了空 body / 一张 1 字节的
     * 占位图 / 一个状态码是 200 的 JSON 错误体」，盯的是**真的把 PNG 二进制读出来**；
     * 具体字节数属于素材，换图不该让判据红。
     *
     * `Cache-Control` 一并钉住（契约 §1.2 冻结值）：默认图是不变的静态素材，没有缓存头意味着
     * 每个棋子、每个列表缩略图都要回源一次，桌面上几十个 `<img>` 就是几十次磁盘读。
     */
    @Test
    void defaultCoverImageIsReadableAnonymouslyAsPng() {
        ResponseEntity<byte[]> resp = getBinary("/api/assets/defaults/scenario-cover.png", null);

        assertThat(resp.getStatusCode()).as("默认图必须匿名可读（<img> 发不出 Authorization 头）")
                .isEqualTo(HttpStatus.OK);
        assertThat(resp.getHeaders().getContentType()).as("必须是 PNG，不能被当成 JSON 或八位流")
                .isEqualTo(MediaType.IMAGE_PNG);
        assertThat(resp.getBody()).as("body 必须是二进制字节").isNotNull();
        assertThat(resp.getBody().length).as("返回了一张真正的图，不是占位空 body").isGreaterThan(1000);

        // 按属性而不是整串比对：`public, max-age=86400` 与 `public,max-age=86400` 都是合法写法，
        // 该抓的是「有没有缓存指令」与「时长对不对」，不是空格
        String cacheControl = resp.getHeaders().getFirst(HttpHeaders.CACHE_CONTROL);
        assertThat(cacheControl).as("默认图必须带 Cache-Control（契约 §1.2 冻结值）").isNotNull();
        assertThat(cacheControl.toLowerCase(Locale.ROOT))
                .as("必须可被公共缓存：实际 %s", cacheControl).contains("public");
        assertThat(cacheControl).as("缓存时长是契约冻结的 86400 秒：实际 %s", cacheControl)
                .contains("max-age=86400");
    }

    /**
     * 契约 §1.2：`{fileName}` 走**白名单**，不在白名单 → `404 / 40400`（**不是 401、不是 500**）。
     *
     * 两个输入都保持"路径形状合法、只有名字不在白名单"这一形态，于是它们**一定**落在
     * `/api/assets/**` 的匿名面上，404 就没有第二种解释了：
     * - `nope.png`——纯白名单外的名字。若实现改成「按名字拼 classpath 路径再打开」，
     *   只要 classpath 里正好有这个文件就会被读出去，这条会红；
     * - 空文件名（尾斜杠）——`{fileName}` 为空时不该进控制器。若实现用 `{fileName:.+}`
     *   这类宽松匹配把空串也吃进来，它会走到「打开一个不存在的文件」→ `NoSuchFileException`，
     *   落到兜底 `500 / 50000`，这条会红。
     *
     * 断言里显式排掉 401 / 500（而不是只判 `isNotFound()`）：`isNotFound()` 已经覆盖状态码，
     * 但把两种典型误判写进 `as(...)` 文案，失败时不必再去翻实现就能定性——
     * 401 = 白名单没生效、请求掉进鉴权链；500 = 名字真的被拿去开文件了。
     */
    @Test
    void defaultImageNameOutsideWhitelistIs404Not401AndNot500() {
        assertImageNotFound("""
                白名单外的文件名（不得 401：那是没走白名单掉进鉴权；不得 500：那是真的去开文件了）""",
                "/api/assets/defaults/nope.png");

        assertImageNotFound("""
                空文件名（尾斜杠：不得 500——说明空串被当成文件名去打开了）""",
                "/api/assets/defaults/");
    }

    /**
     * 契约 §1.2 + 库内 `application.yml` 里有 JWT 密钥与管理员默认口令：**目录穿越不得读到它**。
     *
     * ⚠️ **这条判据的断言形态与任务书给的「404 / 40400」不同，理由是两次实测，不是为了让测试变绿。**
     * 两次实测都在本机独立进程里跑，没有起本项目服务：
     *
     * 1. **`RestClient`（JDK HttpClient）原样送出** `GET /api/assets/defaults/../../application.yml`
     *    ——裸 `ServerSocket` 记录到的请求行就是它，客户端不做归一化。
     * 2. **拦截发生在 Spring Security 的 `StrictHttpFirewall`**（本项目 `SecurityConfig` 没有
     *    替换它，全仓 grep 无 `HttpFirewall` 自定义）：
     *    `/api/assets/defaults/../../application.yml` → `RequestRejectedException:
     *    the URL was not normalized`；而 `/api/assets/defaults/`、`nope.png`、`not-a-hex-id`
     *    三者都被 **ALLOW**（所以上一条与上传那两条判据不受影响）。
     *    `FilterChainProxy` 把这个异常交给默认的 `HttpStatusRequestRejectedHandler`，
     *    它 `sendError(400)`——于是这条路**根本到不了** `AssetController`，
     *    「穿越 → 404」这个具体状态码在这套栈上不可达。
     *
     * 因此这里断言的是**真正要守的安全性质**（比某个具体状态码更难被绕开），三档：
     * 1. 状态码**不是 2xx**（application.yml 没被服务出去）、**不是 5xx**（没有未捕获异常、
     *    没有把归一化后的路径真的拿去开文件）；
     * 2. 状态码是 4xx 里的一种拒绝形态——现值是 `400`（防火墙），但 `401 / 404` 同样算通过，
     *    这样将来若有人换掉防火墙、或换成归一化 + 白名单的先手拦截，判据不会因为"换了正确的
     *    拒绝层"而假红；
     * 3. **响应体不含配置文件内容**（JWT 密钥 / 管理员默认口令的字符串）——这是留给定性用的兜底：
     *    若有人把 `app.assets` 改成"按名字拼路径"的实现且绕过了防火墙，它仍可能返回 4xx，
     *    但只要拼出了内容就一定红在这里。
     */
    @Test
    void defaultImagePathTraversalCannotReadConfigFile() {
        ResponseEntity<byte[]> resp = getBinary("/api/assets/defaults/../../application.yml", null);
        String body = bodyText(resp);
        int status = resp.getStatusCode().value();

        assertThat(status / 100)
                .as("目录穿越必须被 4xx 拒绝——2xx = 把 application.yml 服务出去了；"
                        + "5xx = 归一化后的路径真的去开文件、异常没接住。实际 HTTP %s / body %s", status, body)
                .isEqualTo(4);

        // 反向证据：无论如何都不得把配置文件的内容带出来
        assertThat(body)
                .as("响应体不得包含 application.yml 的内容（JWT 密钥 / 管理员默认口令）")
                .doesNotContain("app.jwt.secret")
                .doesNotContain("flyfish-dev-only-secret")
                .doesNotContain("bootstrap-admin")
                .doesNotContain("Admin12345");
    }

    /**
     * 契约 §1.2 + 批次 22 起的「匿名可达面」口径：放行两张**图**不得连带放开业务接口。
     *
     * 为什么这条与 {@link CorsAndProductionConfigTest} 里的匿名面判据不重复：那边钉的是
     * 「白名单那四条（健康检查 / 注册 / 登录 / 公开分组）还在」；本批新增的 `permitAll`
     * 落在另一处（`/api/assets/**`），而最容易写坏的正是这条新 matcher 的**宽度**——
     * 写成 `/api/assets/**` 没错，写成 `/api/**` 就全放开了。用 `/api/scenarios/mine`
     * （店家专属业务读、**无路径参数**）当探针：它一旦变成匿名可达，这里立刻从 401 变 200。
     */
    @Test
    void addingAnonymousAssetReadsDidNotOpenBusinessEndpoints() {
        ResponseEntity<Map> resp = get("/api/scenarios/mine", null);

        assertThat(resp.getStatusCode()).as("匿名读业务接口必须仍是 401").isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    /**
     * 契约 §1.2 第三行：`POST /api/assets/images` 需要令牌——匿名上传必须 `401 / 40100`。
     *
     * 刻意断言 **401 而不是 403**：本项目的 401 由安全过滤器链给出，403 由方法级
     * `@PreAuthorize` 的 `AccessDeniedException` 给出（见 `GlobalExceptionHandler#handleDenied`）。
     * 如果 `permitAll` 写成 `/api/assets/**`（连 POST 一起放开），请求会先穿过过滤器链、
     * 再被方法级注解拒掉 → 拿到 `403 / 40300`。所以这条同时是**放行宽度的探针**：
     * 401 = 上传仍在鉴权链后面；403 = `permitAll` 写宽了。
     */
    @Test
    void uploadRequiresToken() {
        ResponseEntity<Map> resp = upload(null, PNG_1X1, MediaType.IMAGE_PNG, "anon.png");

        assertThat(resp.getStatusCode()).as("匿名上传必须 401（不是 403——403 说明 permitAll 写宽了）")
                .isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(resp.getBody()).as("匿名被拒也要走统一响应包装").isNotNull();
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.UNAUTHORIZED.code());
    }

    // ==================== 二、上传：成功、校验、不可枚举 ====================

    /**
     * 契约 §1.2：上传成功返回 `{ url: "/api/assets/uploads/<32 位 hex>" }`，且该 URL **能匿名读回原字节**。
     *
     * 四个断言点各防一件事：
     * - URL 形态：`<fileId>` 必须是不含扩展名、不含路径分隔符的 32 位小写十六进制（§1.1）。
     *   带上扩展名就等于让"落盘时按 Content-Type 定扩展名"这条实现细节漏进对外契约；
     * - 回读 200 + `image/png`：证明上传落盘位置与读接口的解析是**同一份约定**，
     *   而不是"上传写一个目录、读的时候去另一个目录找"（这种 bug 只在真实 HTTP 下暴露）；
     * - **字节数与原文件相同 + 逐字节相同**：证明没有有损转换、没有被 multipart 解析截断。
     *
     * 顺带验契约 §1.2 权限口径「登录即可（**任意角色**）」里的"任意角色"：玩家也能上传
     * ——玩家建自己的角色卡时要传立绘，把上传限死在店家会让玩家建卡链路直接断掉。
     */
    @Test
    void uploadReturnsUsableUrlAndTheBytesComeBackIntact() {
        String shop = createShopAndLogin("it_b63a_up_shop_" + suffix);

        String url = uploadOk(shop, PNG_1X1, MediaType.IMAGE_PNG, "pixel.png");

        assertThat(url).as("URL 形态必须是 §1.1 冻结的 /api/assets/uploads/<32 位小写 hex>（无扩展名）")
                .matches(UPLOAD_URL);

        ResponseEntity<byte[]> read = getBinary(url, null);
        assertThat(read.getStatusCode()).as("刚上传的图必须能匿名读回（前端 <img> 直接用它）")
                .isEqualTo(HttpStatus.OK);
        assertThat(read.getHeaders().getContentType()).isEqualTo(MediaType.IMAGE_PNG);
        assertThat(read.getBody()).as("回读的字节数必须与原文件一致（不能有损、也不能被截断）")
                .hasSize(PNG_1X1.length);
        assertThat(read.getBody()).as("回读的字节必须逐字节相同").isEqualTo(PNG_1X1);

        String player = createUserAndLogin("it_b63a_up_player_" + suffix, Roles.PLAYER);
        assertThat(uploadOk(player, PNG_1X1, MediaType.IMAGE_PNG, "mine.png"))
                .as("玩家也能上传（§1.2「登录即可（任意角色）」）").matches(UPLOAD_URL);
    }

    /**
     * 契约 §1.2 的上传校验三条，全是 `400 / 40000`（判定顺序：空 → 超 2MB → `Content-Type`）。
     *
     * ⚠️ 这条判据**隐含一个非显然的实现要求**：Spring 的 multipart 默认上限是
     * `max-file-size = 1MB`。若实现没有把它抬到 2MB 以上，超限那档会在框架层就被
     * `MaxUploadSizeExceededException` 拒掉、落到兜底 `500 / 50000`——契约要求的 `40000`
     * 就永远到不了。所以这条同时钉住「multipart 上限已按契约抬高」。
     *
     * 三个输入各防一件事：空文件防"零字节也建了文件 + 返回一个 200 的 URL"（前端拿到坏图）；
     * 超限防"截断后照收"；`text/plain` 防"只看大小不看类型"——后者最贵，因为一个
     * `text/html` 的"图片"落进上传目录后，只要哪天有人给这个目录配了静态映射就是存储型 XSS。
     */
    @Test
    void uploadValidatesSizeAndContentType() {
        String shop = createShopAndLogin("it_b63a_bad_shop_" + suffix);

        assertUploadRejected(upload(shop, new byte[0], MediaType.IMAGE_PNG, "empty.png"),
                "空文件（size == 0）");

        // 2MB 边界：契约 §1.2 是 `> 2 * 1024 * 1024` 才算超限，所以取 +1 字节；
        // 取 `2MB` 本身会变成"边界内"的正向用例，测不到超限那一支
        byte[] oversize = new byte[2 * 1024 * 1024 + 1];
        assertUploadRejected(upload(shop, oversize, MediaType.IMAGE_PNG, "big.png"),
                "超过 2MB（若这里拿到 500，说明 multipart 上限还停在框架默认的 1MB，见方法注释）");

        assertUploadRejected(upload(shop, PNG_1X1, MediaType.TEXT_PLAIN, "fake.png"),
                "Content-Type 为 text/plain（白名单只认 png / jpeg / webp）");
    }

    /**
     * 契约 §1.2：`{fileId}` 不匹配 `^[0-9a-f]{32}$` 或文件不存在 → `404 / 40400`。
     *
     * 两个输入一个防"猜"、一个防"注"：
     * - 全零 ID：格式合法但不存在。必须是 404，不能因为"格式对了"就掉进
     *   `Files.newInputStream` 抛 `NoSuchFileException` → `500`；
     * - `not-a-hex-id`：格式非法。**尤其不能**被当成相对路径片段拼进落盘目录——
     *   一旦实现写成 `dir.resolve(fileId)` 而没先做正则校验，`..` 这类值就是任意文件读。
     */
    @Test
    void uploadedFileIdsAreNotEnumerable() {
        assertImageNotFound("""
                格式合法但不存在的 fileId（不得 500：那是直接拿去开文件了）""",
                "/api/assets/uploads/00000000000000000000000000000000");

        assertImageNotFound("""
                不匹配 ^[0-9a-f]{32}$ 的 fileId（不得被当成相对路径片段）""",
                "/api/assets/uploads/not-a-hex-id");
    }

    // ==================== 三、剧本封面（契约 §2）====================

    /**
     * 契约 §2.2：不传 `coverUrl` → 生效值是默认图地址、`coverIsDefault = true`；**列表页也带这两个字段**。
     *
     * 为什么必须连列表一起验：`ScenarioView` 是一个 record，但装配点有两个
     * （创建 / 详情走 `ScenarioView.of`，列表走 stream 映射）。「详情有、列表漏」是同一份视图
     * 最常见的退化方式，而列表恰好是用户第一眼看到的页面。
     *
     * 两个断言必须成对：只验 `coverIsDefault` 会让「`coverUrl` 留 null」的实现也绿
     * （前端拿到 null 画不出图）；只验 `coverUrl` 会让「写死默认图、无视用户自定义封面」的实现绿。
     */
    @Test
    void scenarioWithoutCustomCoverFallsBackToDefaultInDetailAndList() {
        String shop = createShopAndLogin("it_b63a_sc_def_" + suffix);

        ResponseEntity<Map> created = post("/api/scenarios",
                Map.of("scenarioName", "默认封面剧本_" + suffix, "scenarioSummary", "简介"), shop);
        assertThat(created.getStatusCode()).as("不传 coverUrl 应当建成功：%s", created.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(created);
        String scenarioId = body.get("scenarioId").toString();

        assertThat(body.get("coverUrl")).as("生效值 = 默认封面，永不为 null（§2.2）")
                .isEqualTo(DEFAULT_SCENARIO_COVER);
        assertThat(body.get("coverIsDefault")).as("没有自定义封面 → true").isEqualTo(true);

        // 列表页：同一份 ScenarioView 的第二个装配点
        Map<String, Object> row = rowById(dataList(get("/api/scenarios/mine", shop)), "scenarioId", scenarioId);
        assertThat(row.get("coverUrl")).as("列表页也必须给生效值（不是 null、也不是库内原值）")
                .isEqualTo(DEFAULT_SCENARIO_COVER);
        assertThat(row.get("coverIsDefault")).as("列表页也必须给布尔").isEqualTo(true);
    }

    /**
     * 契约 §2.2：自定义封面原样回显、`coverIsDefault = false`；`PUT` 能改；**`PUT` 传 null 不改**。
     *
     * 三个断言对应三个不同口径：
     * 1. 建时给值 → 原样回显（不做归一化、不强制补默认）；
     * 2. `PUT` 换封面 → 生效，且**库里也变了**（只回显不算数）；
     * 3. **`PUT` 传 `coverUrl = null` → 保持原值**。这是契约 §2.2 明文的口径（`null = 不改`），
     *    与 §4.1 改卡「只改非空项」是同一条纪律。若实现把 null 当"清空"，用户只要在编辑弹窗里
     *    动一下别的字段，封面就被静默重置成默认图——这种数据丢失不报错，下次打开才发现。
     */
    @Test
    void scenarioCustomCoverIsEchoedAndUpdateOnlyTouchesProvidedValues() {
        String shop = createShopAndLogin("it_b63a_sc_cus_" + suffix);
        String first = uploadOk(shop, PNG_1X1, MediaType.IMAGE_PNG, "cover1.png");
        String second = uploadOk(shop, PNG_1X1, MediaType.IMAGE_PNG, "cover2.png");

        Map<String, Object> createBody = new LinkedHashMap<>();
        createBody.put("scenarioName", "自定义封面剧本_" + suffix);
        createBody.put("scenarioSummary", "简介");
        createBody.put("coverUrl", first);
        ResponseEntity<Map> created = post("/api/scenarios", createBody, shop);
        assertThat(created.getStatusCode()).as("带 coverUrl 建剧本应当成功：%s", created.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> body = data(created);
        String scenarioId = body.get("scenarioId").toString();
        assertThat(body.get("coverUrl")).as("自定义封面原样回显").isEqualTo(first);
        assertThat(body.get("coverIsDefault")).as("有自定义封面 → false").isEqualTo(false);

        // 改：换成另一张上传图
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("coverUrl", second);
        ResponseEntity<Map> updated = put("/api/scenarios/" + scenarioId, change, shop);
        assertThat(updated.getStatusCode()).as("改封面应当成功：%s", updated.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(updated).get("coverUrl")).as("PUT 改成第二张后生效值跟着变").isEqualTo(second);
        assertThat(data(updated).get("coverIsDefault")).isEqualTo(false);

        // 改：显式传 null = **不改**（契约 §2.2）
        // 刻意把 coverUrl 这个**键**写出来并给 null：省略键与显式 null 在契约里同义，
        // 但显式 null 才能压住"实现按 containsKey 判断是否改"这类写法
        Map<String, Object> nullCover = new LinkedHashMap<>();
        nullCover.put("scenarioName", "改了名字但封面不动_" + suffix);
        nullCover.put("coverUrl", null);
        ResponseEntity<Map> untouched = put("/api/scenarios/" + scenarioId, nullCover, shop);
        assertThat(untouched.getStatusCode()).as("PUT 传 coverUrl = null 应当成功（只是不改）：%s",
                untouched.getBody()).isEqualTo(HttpStatus.OK);
        assertThat(data(untouched).get("coverUrl")).as("coverUrl = null ≠ 清空：必须保持原来的自定义封面")
                .isEqualTo(second);
        assertThat(data(untouched).get("scenarioName")).as("同一请求里给了的名字照常改")
                .isEqualTo("改了名字但封面不动_" + suffix);

        // 库里也必须是第二张
        assertThat(jdbc.queryForObject(
                "select cover_url from public.t_scenario where scenario_id = ?", String.class, scenarioId))
                .as("数据库里存的仍是用户填的第二张").isEqualTo(second);
    }

    /**
     * 契约 §2.2：`coverUrl` 上限 500 字符（`@Size(max = 500)`），501 → `400 / 40000`。
     *
     * 为什么单独一条：500 既是**列宽**（`varchar(500)`）又是 Bean Validation 上限，同源口径。
     * 少了长度约束时，超长值会在写库那一刻才炸成 `500`（H2 的 `Value too long`），
     * 而调用方拿到"服务器内部错误"——一个纯粹的表单错误被报成了系统故障。
     */
    @Test
    void scenarioCoverUrlLongerThan500IsRejected() {
        String shop = createShopAndLogin("it_b63a_sc_len_" + suffix);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("scenarioName", "超长封面_" + suffix);
        body.put("coverUrl", "/api/assets/uploads/" + "a".repeat(501));
        ResponseEntity<Map> resp = post("/api/scenarios", body, shop);

        assertThat(resp.getStatusCode()).as("501 字符的 coverUrl 是调用方错误，应为 400 而不是 500：%s",
                resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody().get("code")).isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    // ==================== 四、世界观封面（契约 §3）====================

    /**
     * 契约 §3.2：世界观的默认封面 / 自定义封面 / 列表返回，口径与剧本那两条相同。
     *
     * 与剧本的差别只有两处，都在这里钉住：
     * 1. 默认图是 `worldview-cover.png` 而不是剧本那张——`DefaultAssets` 里两个方法是分开的，
     *    最容易写坏的正是"复制粘贴剧本那行忘了换文件名"（此时封面能显示，只是显示错的那张，
     *    肉眼在列表页上很难发现）；
     * 2. `GET /api/worldviews` 是"我创建的"列表（另两个列表共用同一个 `WorldviewView`），
     *    列表里两个世界观的取值必须**各归各位**——防"列表给所有行填同一个值"。
     */
    @Test
    void worldviewCoverFallsBackToDefaultAndEchoesCustomValue() {
        String shop = createShopAndLogin("it_b63a_wv_" + suffix);
        String defaultCover = "/api/assets/defaults/worldview-cover.png";

        ResponseEntity<Map> defaultOne = post("/api/worldviews",
                Map.of("worldviewTitle", "默认封面世界观_" + suffix, "worldviewContent", "正文"), shop);
        assertThat(defaultOne.getStatusCode()).as("建世界观应当成功：%s", defaultOne.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> defaultBody = data(defaultOne);
        String defaultId = defaultBody.get("worldviewId").toString();
        assertThat(defaultBody.get("coverUrl")).as("不传 coverUrl → 世界观默认封面（不是剧本那张）")
                .isEqualTo(defaultCover);
        assertThat(defaultBody.get("coverIsDefault")).isEqualTo(true);

        // 自定义封面
        String uploaded = uploadOk(shop, PNG_1X1, MediaType.IMAGE_PNG, "wv.png");
        Map<String, Object> customCreate = new LinkedHashMap<>();
        customCreate.put("worldviewTitle", "自定义封面世界观_" + suffix);
        customCreate.put("worldviewContent", "正文");
        customCreate.put("coverUrl", uploaded);
        ResponseEntity<Map> customOne = post("/api/worldviews", customCreate, shop);
        assertThat(customOne.getStatusCode()).as("带 coverUrl 建世界观应当成功：%s", customOne.getBody())
                .isEqualTo(HttpStatus.OK);
        Map<String, Object> customBody = data(customOne);
        String customId = customBody.get("worldviewId").toString();
        assertThat(customBody.get("coverUrl")).as("自定义封面原样回显").isEqualTo(uploaded);
        assertThat(customBody.get("coverIsDefault")).isEqualTo(false);

        // 详情页（同一份 WorldviewView 的第二个装配点）
        Map<String, Object> detail = data(get("/api/worldviews/" + defaultId, shop));
        assertThat(detail.get("coverUrl")).as("详情页也要给生效值").isEqualTo(defaultCover);
        assertThat(detail.get("coverIsDefault")).isEqualTo(true);

        // 列表页：两个世界观各归各位
        List<Map<String, Object>> mine = dataList(get("/api/worldviews", shop));
        Map<String, Object> defaultRow = rowById(mine, "worldviewId", defaultId);
        Map<String, Object> customRow = rowById(mine, "worldviewId", customId);
        assertThat(defaultRow.get("coverUrl")).isEqualTo(defaultCover);
        assertThat(defaultRow.get("coverIsDefault")).isEqualTo(true);
        assertThat(customRow.get("coverUrl")).as("列表里自定义封面不能被默认值覆盖").isEqualTo(uploaded);
        assertThat(customRow.get("coverIsDefault")).isEqualTo(false);

        // 改：换封面生效，再传 null 不改（与剧本 §2.2 同一套口径）
        String second = uploadOk(shop, PNG_1X1, MediaType.IMAGE_PNG, "wv2.png");
        Map<String, Object> change = new LinkedHashMap<>();
        change.put("coverUrl", second);
        ResponseEntity<Map> changed = put("/api/worldviews/" + customId, change, shop);
        assertThat(changed.getStatusCode()).as("改世界观封面应当成功：%s", changed.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(changed).get("coverUrl")).isEqualTo(second);

        Map<String, Object> nullCover = new LinkedHashMap<>();
        nullCover.put("worldviewTitle", "只改标题_" + suffix);
        nullCover.put("coverUrl", null);
        ResponseEntity<Map> untouched = put("/api/worldviews/" + customId, nullCover, shop);
        assertThat(untouched.getStatusCode()).as("PUT coverUrl = null 应当成功：%s", untouched.getBody())
                .isEqualTo(HttpStatus.OK);
        assertThat(data(untouched).get("coverUrl")).as("coverUrl = null ≠ 清空").isEqualTo(second);
    }

    // ==================== 五、权限：新字段没绕开原有口径 ====================

    /**
     * 契约 §2 / §3 都只加字段、**不动权限**：玩家依然拿不到剧本与世界观。
     *
     * 为什么这条必须单独存在：这一批动了 `ScenarioController` 的 DTO 与 `ScenarioView`，
     * 而玩家在剧本与世界观两边都是 `40300`（批次 35 起整个世界观模块对玩家关闭）。
     * 加字段时"顺手把 `@PreAuthorize` 调整一下"是最常见的附带损伤，代价是整条内容链对玩家可见
     * ——那是产品口径上明确说"不做"的东西（见 `ScenarioController` 类注释里的已知推论）。
     */
    @Test
    void playerStillCannotReachScenarioOrWorldview() {
        String player = createUserAndLogin("it_b63a_pl_" + suffix, Roles.PLAYER);

        ResponseEntity<Map> scenario = post("/api/scenarios",
                Map.of("scenarioName", "玩家想建的剧本_" + suffix), player);
        assertThat(scenario.getStatusCode()).as("玩家建剧本必须仍是 403").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(scenario.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());

        ResponseEntity<Map> worldview = post("/api/worldviews",
                Map.of("worldviewTitle", "玩家想建的世界观_" + suffix), player);
        assertThat(worldview.getStatusCode()).as("玩家建世界观必须仍是 403").isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(worldview.getBody().get("code")).isEqualTo(ErrorCode.FORBIDDEN.code());
    }

    // ==================== 辅助 ====================

    /**
     * 匿名 / 带令牌读一个**二进制**端点。
     *
     * 不能复用基座的 `get`：它固定 `Accept: application/json`，拿图片会先撞
     * `HttpMediaTypeNotAcceptableException` → `406`，测到的根本不是图片这条路。
     */
    private ResponseEntity<byte[]> getBinary(String url, String token) {
        RestClient.RequestHeadersSpec<?> spec = client.get().uri(url).accept(MediaType.ALL);
        if (token != null && !token.isBlank()) {
            // 返回值是同一个 spec（泛型自类型），基座也是这么写的：直接忽略返回值，不重新赋值
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.retrieve()
                .onStatus(status -> true, (request, response) -> {
                    // 与基座同口径：4xx/5xx 也要原样拿回来做断言
                })
                .toEntity(byte[].class);
    }

    /**
     * 发一次 `multipart/form-data` 上传。字段名固定 `file`（契约 §1.2）。
     *
     * 显式给 part 的 `Content-Type` 与 `filename`：
     * - 前者正是被测的那一档校验（`text/plain` → `40000`）；
     * - 后者让容器把它当**文件**而不是普通表单字段解析（没有 filename 时
     *   `MultipartFile` 可能绑不上，空文件那条就测不到 `size == 0`）。
     */
    private ResponseEntity<Map> upload(String token, byte[] bytes, MediaType partType, String fileName) {
        MultipartBodyBuilder builder = new MultipartBodyBuilder();
        builder.part("file", bytes).contentType(partType).filename(fileName);

        RestClient.RequestBodySpec spec = client.post().uri("/api/assets/images")
                .contentType(MediaType.MULTIPART_FORM_DATA)
                .accept(MediaType.APPLICATION_JSON);
        if (token != null && !token.isBlank()) {
            spec.header(HttpHeaders.AUTHORIZATION, "Bearer " + token);
        }
        return spec.body(builder.build())
                .retrieve()
                .onStatus(status -> true, (request, response) -> {
                })
                .toEntity(Map.class);
    }

    /** 上传成功 → 返回 `data.url`，并顺带压住"成功也必须是 200 + 统一包装"。 */
    private String uploadOk(String token, byte[] bytes, MediaType partType, String fileName) {
        ResponseEntity<Map> resp = upload(token, bytes, partType, fileName);
        assertThat(resp.getStatusCode()).as("上传应当成功：%s", resp.getBody()).isEqualTo(HttpStatus.OK);
        Object url = data(resp).get("url");
        assertThat(url).as("成功响应里必须有 url：%s", resp.getBody()).isNotNull();
        return url.toString();
    }

    private void assertUploadRejected(ResponseEntity<Map> resp, String why) {
        assertThat(resp.getStatusCode()).as("%s 应被拒为 400（不是 200，也不是 500/50000）：%s",
                why, resp.getBody()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(resp.getBody()).as("%s：错误也要走统一响应包装", why).isNotNull();
        assertThat(resp.getBody().get("code")).as("%s：code 应为 40000", why)
                .isEqualTo(ErrorCode.PARAM_INVALID.code());
    }

    /**
     * 「图不存在」的统一断言：**404 + code 40400**，且错误体仍是统一响应包装。
     *
     * 为什么走 {@link #getBinary} 而不是基座的 `get`：这两个端点成功时返回 `image/png`。
     * 基座的 `get` 固定 `Accept: application/json`，在**成功**路径上会撞
     * `HttpMediaTypeNotAcceptableException` → `406`；虽然这里断的是失败路径（404 的 body
     * 是 JSON，`Accept: application/json` 也能过），但同一条判据两头的 `Accept` 不一致时，
     * 一旦实现把 404 也写成 `image/png` 的空 body，两种写法的结论就不同了。
     * 统一用 `Accept: *\/*` 读二进制，判据只依赖状态码与 body 字节，不依赖协商结果。
     *
     * 消息里带上实际状态与 body：这条判据抓的正是 401 / 500 这两种"看起来也是错"的退化，
     * 失败信息不写明就没人分得清是实现错了还是走了另一条正确路径。
     */
    private void assertImageNotFound(String why, String url) {
        ResponseEntity<byte[]> resp = getBinary(url, null);
        String body = bodyText(resp);

        assertThat(resp.getStatusCode()).as("%s。实际 HTTP %s / body %s", why,
                        resp.getStatusCode(), body)
                .isEqualTo(HttpStatus.NOT_FOUND);
        assertThat(body).as("%s：404 也要走统一响应包装（body 应为 JSON）", why)
                .contains("\"code\":" + ErrorCode.NOT_FOUND.code());
    }

    /** 按主键取列表里那一行；取不到直接失败（比 `get(0)` 稳：列表里还有别人的数据）。 */
    private Map<String, Object> rowById(List<Map<String, Object>> rows, String idKey, String id) {
        return rows.stream()
                .filter(row -> id.equals(String.valueOf(row.get(idKey))))
                .findFirst()
                .orElseThrow(() -> new AssertionError("列表里没有这一行：" + idKey + "=" + id));
    }

    /** 把 `getBinary` 的 body 当文本看（只为在泄露场景下给出可读的失败证据）。 */
    private String bodyText(ResponseEntity<byte[]> resp) {
        byte[] body = resp.getBody();
        return body == null ? "" : new String(body, StandardCharsets.UTF_8);
    }

    private static byte[] hex(String value) {
        byte[] out = new byte[value.length() / 2];
        for (int i = 0; i < out.length; i++) {
            out[i] = (byte) Integer.parseInt(value.substring(i * 2, i * 2 + 2), 16);
        }
        return out;
    }
}
