package com.flyfish.prd.mcp;

import com.flyfish.prd.asset.AssetDtos;
import com.flyfish.prd.asset.AssetStorage;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import com.flyfish.prd.security.CurrentUser;
import com.flyfish.prd.security.Roles;
import com.flyfish.prd.shopgroup.ShopGroupService;
import com.flyfish.prd.trade.ItemPriceDtos;
import com.flyfish.prd.trade.ItemPriceService;
import com.flyfish.prd.user.UserDtos;
import com.flyfish.prd.user.UserEntity;
import com.flyfish.prd.user.UserService;
import org.springframework.ai.mcp.annotation.McpTool;
import org.springframework.ai.mcp.annotation.McpToolParam;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.core.io.Resource;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import tools.jackson.databind.ObjectMapper;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Pattern;

/**
 * MCP 适配层：**价格表（店铺价格）**与**图片上传**工具（4 个）。
 *
 * ## 仍然只是既有 Service 的一层包装
 *
 * | 工具 | REST 同源 | 实际落点 |
 * |---|---|---|
 * | `list_shop_prices` | `GET /api/shop/{shopId}/prices` | `ItemPriceService#listForShop` |
 * | `set_shop_price` | `PUT /api/shop/{shopId}/prices/{itemId}/{currencyItemId}` | `ItemPriceService#upsert` |
 * | `list_pricing_shops` | `GET /api/admin/users?userType=SHOP` | `UserService#listShopAndPlayerAccounts` + `ShopGroupService#namesByIds` |
 * | `upload_image` | `POST /api/assets/images`（multipart 字段 `file`） | `AssetStorage#store(MultipartFile)` |
 *
 * 权限判定、店铺归属（`requireManageableShop`）、价格范围与物品/货币校验、
 * 图片的体积/类型校验顺序与落盘全部在既有 Service / Storage 里，这里**不重写第二套真源**。
 *
 * ## 身份与权限
 *
 * 每个 {@code @McpTool} 方法第一行都调 {@link #assertShopRole()}（判据与文案同 {@link McpTools}）。
 * 身份只来自令牌：{@link CurrentUser#id()}，管理员判定为 {@link Roles#ADMIN} 是否等于
 * {@link CurrentUser#type()}（与 {@code ShopPriceController#isAdmin} 同款）。
 * `list_pricing_shops` 更严：仅管理员（与 `AdminController#listUsers` 的 `hasRole('ADMIN')` 对应）。
 *
 * ## 异常一律往外抛
 *
 * 这里没有 try/catch：{@link BizException} 直接冒到 MCP 层变成 `isError=true` 的可读结果，
 * 与 REST 的错误码、错误文案保持一致。
 *
 * ## 返回
 *
 * 返回值都是既有出参序列化后的 JSON 字符串，与 REST 的 `data` 同形：
 * `List<PriceRowView>` / `PriceRowView` / `List<AdminUserView>` / `UploadedAssetView`。
 */
@Component
public class McpPriceAssetTools {

    /** Base64 正文字符集（标准字母表；不含 data URL 前缀与空白，那些在解码前剥掉）。 */
    private static final Pattern BASE64_CORE = Pattern.compile("[A-Za-z0-9+/]+");

    /** MCP 入参是文本而非 multipart，畸形 Base64 没有对应的 REST 文案，统一按参数不合法报。 */
    private static final String BASE64_INVALID_MESSAGE =
            "contentBase64 不是合法的 Base64 图片数据（应为标准 Base64，可带 data:image/...;base64, 前缀）";

    private final ItemPriceService itemPriceService;
    private final UserService userService;
    private final ShopGroupService shopGroupService;
    private final AssetStorage assetStorage;
    private final ObjectMapper objectMapper;

    public McpPriceAssetTools(ItemPriceService itemPriceService,
                              UserService userService,
                              ShopGroupService shopGroupService,
                              AssetStorage assetStorage,
                              ObjectMapper objectMapper) {
        this.itemPriceService = itemPriceService;
        this.userService = userService;
        this.shopGroupService = shopGroupService;
        this.assetStorage = assetStorage;
        this.objectMapper = objectMapper;
    }

    // ---------- 价格表 ----------

    /**
     * 列出某店家的全部价格行（店铺视角，不聚合）。
     *
     * `effectiveShopId`：传了非空白 `shopId` 就用它（管理员可指任意 SHOP；店家传别人的店会被
     * Service 判 `40302`）；不传则用 {@link CurrentUser#id()}——店家即自己的店；
     * 管理员不传时拿自己的 id 进 Service，因其不是 SHOP 账号会被 Service 拒绝，与 REST 同源。
     */
    @McpTool(name = "list_shop_prices",
            description = "列出某店家价格表的全部价格行（店铺视角，不聚合；每行含 priceId / itemId / "
                    + "itemName / currencyItemId / currencyName / price / createdAt / updatedAt）。"
                    + "shopId 可选：店家不传 = 看自己的店；管理员可传任意 SHOP 账号的 userId 查看该店价格"
                    + "（名单可用 list_pricing_shops 获取）；管理员不传会因自身不是 SHOP 被服务层拒绝。"
                    + "仅店家/管理员可用（与 REST 同一套权限）；店家看别家店返回 40302。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listShopPrices(
            @McpToolParam(description = "要查看的店家账号用户ID（可选）。不传或空白 = 当前登录账号自己的店；"
                    + "管理员查看任意 SHOP 时必须传目标 SHOP 的 userId。", required = false) String shopId) {
        assertShopRole();
        String effectiveShopId = effectiveShopId(shopId);
        List<ItemPriceDtos.PriceRowView> rows =
                itemPriceService.listForShop(CurrentUser.id(), isAdmin(), effectiveShopId);
        return toJson(rows);
    }

    /**
     * 设价 / 改价（upsert）：同一店家同一 `(物品, 货币)` 只有一行，存在则覆盖旧价。
     *
     * 校验判序完全交给 {@link ItemPriceService#upsert}：权限/归属 → price 必填与范围
     * 1..999999 → 物品存在且启用 → 货币存在、启用且 `is_currency = 1`。这里不预筛参数。
     */
    @McpTool(name = "set_shop_price",
            description = "设价 / 改价（upsert）：给某店家的一条（物品, 货币）组合设置单价，已有记录则覆盖旧价"
                    + "（无历史版本）。返回该价格行 PriceRowView。itemId / currencyItemId / price 必填；"
                    + "price 必须是 1..999999 的整数；物品与货币都必须存在且启用，货币必须 is_currency = 1。"
                    + "shopId 可选：店家不传 = 维护自己的店（不能改别家，否则 40302）；"
                    + "管理员可代任意 SHOP 账号定价，此时必须传目标 SHOP 的 userId。"
                    + "仅店家/管理员可用（与 REST 同一套权限）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = true,
                    idempotentHint = true, openWorldHint = false))
    public String setShopPrice(McpPriceAssetInputs.SetShopPriceInput input) {
        assertShopRole();
        String effectiveShopId = effectiveShopId(input.shopId());
        ItemPriceDtos.PriceRowView row = itemPriceService.upsert(
                CurrentUser.id(), isAdmin(), effectiveShopId,
                input.itemId(), input.currencyItemId(), input.price());
        return toJson(row);
    }

    /**
     * 管理员在价格表页切换「代定价店家」用的名单（仅管理员）。
     *
     * 与 {@code AdminController#listUsers} 同款实现：取所有 SHOP 账号（新建在前），
     * 再按 `groupId` 批量换 `groupName`，映射为 {@link UserDtos.AdminUserView}。
     * 非管理员一律 `40300`，文案与管理员接口的语义对齐。
     */
    @McpTool(name = "list_pricing_shops",
            description = "仅管理员：列出可代定价的店家（SHOP）账号名单，供定价前选择目标店家。"
                    + "返回 AdminUserView 列表（userId / userType / loginName / nickname / phone / avatarUrl / "
                    + "gender / intro / status / lastLoginAt / createdAt / groupId / groupName），"
                    + "与 GET /api/admin/users?userType=SHOP 的 data 同形；不含管理员与玩家账号。"
                    + "店家或玩家调用返回 40300。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = true, destructiveHint = false,
                    idempotentHint = true, openWorldHint = false))
    public String listPricingShops() {
        assertShopRole();
        if (!isAdmin()) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "没有权限（" + ErrorCode.FORBIDDEN.code() + "）：仅管理员可列出可代定价的店家账号");
        }
        List<UserEntity> users = userService.listShopAndPlayerAccounts("SHOP", null, null);
        Map<String, String> groupNames = shopGroupService.namesByIds(
                users.stream().map(UserEntity::getGroupId).filter(Objects::nonNull).toList());
        List<UserDtos.AdminUserView> views = users.stream()
                .map(user -> UserDtos.AdminUserView.of(user,
                        user.getGroupId() == null ? null : groupNames.get(user.getGroupId())))
                .toList();
        return toJson(views);
    }

    // ---------- 图片上传 ----------

    /**
     * 上传一张图片：Base64 文本 → 内存中的 {@link MultipartFile} 适配器 → {@link AssetStorage#store}。
     *
     * REST 的 multipart 由浏览器给出 Content-Type 与原始字节；MCP 只有文本，所以：
     *
     * - **MIME** 按 `fileName` 扩展名映射：png → `image/png`，jpg/jpeg → `image/jpeg`，
     *   webp → `image/webp`；其它（或没有扩展名 / fileName 为空）返回 `null`，
     *   由 `AssetStorage.store` 按它的白名单拒绝（`40000` 同一句文案）。
     * - **Base64**：可带 `data:image/...;base64,` 前缀；允许换行与空白；可省略末尾补齐的 `=`。
     *   空文本 / 全空白按 0 字节交给 store，得到与 REST 空文件相同的「请选择要上传的图片文件」。
     *   畸形 Base64 是 MCP 文本入参特有的问题，报 `40000`。
     * - **校验顺序**与 REST 一致：空 → 超过 2MB → 类型白名单。解码前先按 Base64 长度估算解码后
     *   字节数，超限直接报与 store 相同的「图片不得超过 2MB」（同时避免为大载荷分配内存），
     *   因此"既超大又是未知类型"仍先报体积错误，与 store 先判体积后判类型一致。
     * - 非空、不超限、类型合法时构造适配器交给 `AssetStorage.store`，落盘、fileId 分配与
     *   错误处理全在 store 内；成功返回 `UploadedAssetView(url)`，与 REST 的 data 同形。
     */
    @McpTool(name = "upload_image",
            description = "上传一张图片并返回可用的图片地址 {url}（如 /api/assets/uploads/<fileId>），"
                    + "可用于封面 / 立绘 / 图标等需要图片 URL 的字段。仅支持 PNG / JPEG / WebP，"
                    + "解码后须非空且不超过 2MB；fileName 的扩展名决定 MIME 类型"
                    + "（.png/.jpg/.jpeg/.webp，大小写不敏感，其它扩展名会被拒绝）。"
                    + "contentBase64 为图片字节的标准 Base64 文本，可带 data:image/png;base64, 前缀。"
                    + "每次上传都会生成新的 fileId，不幂等。仅店家/管理员可用（MCP 权限闸）；"
                    + "图片类型与大小的校验、落盘由 AssetStorage 负责（与 REST 上传同一套规则）。",
            annotations = @McpTool.McpAnnotations(readOnlyHint = false, destructiveHint = false,
                    idempotentHint = false, openWorldHint = false))
    public String uploadImage(McpPriceAssetInputs.UploadImageInput input) {
        assertShopRole();
        byte[] content = decodeImageBase64(input.contentBase64());
        MultipartFile file = new InMemoryMultipartFile(
                input.fileName(), contentTypeOf(input.fileName()), content);
        String fileId = assetStorage.store(file);
        return toJson(new AssetDtos.UploadedAssetView(AssetStorage.uploadedUrlOf(fileId)));
    }

    // ---------- 内部辅助 ----------

    /**
     * 价格工具实际生效的店家 id：显式传入的非空白 shopId 优先，否则回落到当前登录账号。
     *
     * `trim` 与页面 / REST 对空白输入的口径一致（空白等同于未传）。
     */
    private static String effectiveShopId(String shopId) {
        return shopId != null && !shopId.isBlank() ? shopId.trim() : CurrentUser.id();
    }

    /**
     * 把 MCP 的 Base64 文本解成图片原始字节。
     *
     * 返回空数组（而不是在工具内报「必填」）的情形：null / 空白文本——让
     * `AssetStorage.store` 的判序第 1 条给出与 REST 空文件一致的文案。
     *
     * 超过 2MB 的判定放在真正解码之前（由 Base64 长度换算解码后字节数），
     * 文案与 `AssetStorage.store` 第 2 条逐字一致。
     */
    private static byte[] decodeImageBase64(String contentBase64) {
        if (contentBase64 == null || contentBase64.isBlank()) {
            return new byte[0];
        }
        String raw = contentBase64.trim();
        if (raw.regionMatches(true, 0, "data:", 0, 5)) {
            int comma = raw.indexOf(',');
            if (comma < 0
                    || !raw.substring(0, comma).toLowerCase(Locale.ROOT).contains(";base64")) {
                throw new BizException(ErrorCode.PARAM_INVALID, BASE64_INVALID_MESSAGE);
            }
            raw = raw.substring(comma + 1);
        }
        String clean = raw.replaceAll("\\s+", "");
        if (clean.isEmpty()) {
            return new byte[0];
        }
        int end = clean.length();
        while (end > 0 && clean.charAt(end - 1) == '=') {
            end--;
        }
        int givenPadding = clean.length() - end;
        String core = clean.substring(0, end);
        if (core.isEmpty()
                || core.length() % 4 == 1
                || givenPadding > 2
                || (givenPadding > 0 && clean.length() % 4 != 0)
                || !BASE64_CORE.matcher(core).matches()) {
            throw new BizException(ErrorCode.PARAM_INVALID, BASE64_INVALID_MESSAGE);
        }
        int paddedLength = core.length() + (4 - core.length() % 4) % 4;
        int totalPadding = paddedLength - core.length();
        long decodedLength = (long) (paddedLength / 4) * 3 - totalPadding;
        if (decodedLength > AssetStorage.MAX_FILE_BYTES) {
            throw new BizException(ErrorCode.PARAM_INVALID, "图片不得超过 2MB");
        }
        String normalized = core + "=".repeat(totalPadding);
        return Base64.getDecoder().decode(normalized);
    }

    /**
     * 按文件名扩展名映射 Content-Type（与 REST multipart 时浏览器给出的 MIME 对应）。
     *
     * 只认三种白名单 MIME；未知返回 `null`，由 `AssetStorage.store` 第 3 条统一拒绝。
     */
    private static String contentTypeOf(String fileName) {
        if (fileName == null) {
            return null;
        }
        String trimmed = fileName.trim();
        int dot = trimmed.lastIndexOf('.');
        if (dot < 0 || dot == trimmed.length() - 1) {
            return null;
        }
        return switch (trimmed.substring(dot + 1).toLowerCase(Locale.ROOT)) {
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            default -> null;
        };
    }

    /** 是否管理员：与 {@code ShopPriceController#isAdmin} 同款判据。 */
    private static boolean isAdmin() {
        return Roles.ADMIN.equals(CurrentUser.type());
    }

    /**
     * **MCP 的权限闸门**，与 {@link McpTools#assertShopRole()} 同一句判据、同一段文案。
     *
     * 角色取自 {@link CurrentUser#isShop()}（调用者在 `/mcp` 出示的令牌，管理员算店家），
     * 不另造鉴权上下文。抛业务异常而不是返回空结果，MCP 会转成 `isError=true` 的可读文本。
     */
    private void assertShopRole() {
        if (!CurrentUser.isShop()) {
            throw new BizException(ErrorCode.FORBIDDEN,
                    "没有权限（" + ErrorCode.FORBIDDEN.code() + "）：MCP 工具与 REST 同源，"
                            + "只对店家/管理员开放");
        }
    }

    private String toJson(Object value) {
        return objectMapper.writeValueAsString(value);
    }

    /**
     * 极简的内存 {@link MultipartFile} 适配器：把 Base64 解出的字节交给
     * {@link AssetStorage#store(MultipartFile)}，不改动既有 Storage / Controller / Service。
     *
     * `AssetStorage.store` 实际只用 `isEmpty()` / `getSize()` / `getContentType()` /
     * `getInputStream()`；其余方法给出合理值（字段名与 REST 表单字段一致为 `file`，
     * 原始文件名、字节数组可读）或对不支持的落盘式 `transferTo` 抛 `UnsupportedOperationException`。
     */
    private static final class InMemoryMultipartFile implements MultipartFile {

        private final String originalFilename;
        private final String contentType;
        private final byte[] content;

        private InMemoryMultipartFile(String originalFilename, String contentType, byte[] content) {
            this.originalFilename = originalFilename;
            this.contentType = contentType;
            this.content = content;
        }

        @Override
        public String getName() {
            return "file";
        }

        @Override
        public String getOriginalFilename() {
            return originalFilename;
        }

        @Override
        public String getContentType() {
            return contentType;
        }

        @Override
        public boolean isEmpty() {
            return content.length == 0;
        }

        @Override
        public long getSize() {
            return content.length;
        }

        @Override
        public byte[] getBytes() {
            return content.clone();
        }

        @Override
        public InputStream getInputStream() {
            return new ByteArrayInputStream(content);
        }

        @Override
        public Resource getResource() {
            return new ByteArrayResource(content);
        }

        @Override
        public void transferTo(File dest) throws IOException, IllegalStateException {
            throw new UnsupportedOperationException("MCP 图片上传为内存适配器，不支持 transferTo");
        }

        @Override
        public void transferTo(Path dest) throws IOException, IllegalStateException {
            throw new UnsupportedOperationException("MCP 图片上传为内存适配器，不支持 transferTo");
        }
    }
}
