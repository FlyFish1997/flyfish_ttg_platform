package com.flyfish.prd.asset;

import com.flyfish.prd.common.ApiResponse;
import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.FileSystemResource;
import org.springframework.core.io.Resource;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MaxUploadSizeExceededException;
import org.springframework.web.multipart.MultipartFile;

import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 资源接口（接口契约 **§63.3**，4 个端点）。业务口径：默认素材通用规则 §25 R5 / R6。
 *
 * <table>
 *   <caption>端点与权限</caption>
 *   <tr><th>方法</th><th>路径</th><th>权限</th></tr>
 *   <tr><td>GET</td><td>`/api/assets/defaults/{fileName}`</td><td><b>匿名</b></td></tr>
 *   <tr><td>GET</td><td>`/api/assets/defaults/cell-types`</td><td><b>匿名</b></td></tr>
 *   <tr><td>GET</td><td>`/api/assets/uploads/{fileId}`</td><td><b>匿名</b></td></tr>
 *   <tr><td>POST</td><td>`/api/assets/images`</td><td>登录即可（任意角色）</td></tr>
 * </table>
 *
 * # 为什么两个读端点是匿名的
 *
 * 图片是要塞进 `<img src>` / `THREE.TextureLoader` 的：浏览器与 WebGL 拉图片时**不会**带
 * `Authorization` 头（Bearer 令牌存在 localStorage，只有 `fetch` 才带得动）。如果这两个端点要令牌，
 * 剧本封面、角色立绘、3D 棋子立绘就全部画不出来。放开的是**只读、无归属、无隐私**的内置图
 * 与"知道 32 位 fileId 才能取到"的上传图——fileId 是随机 UUID，猜不到，也没有任何列表接口能枚举它。
 * 这条是默认素材通用规则 **§25 R6** 的「读取不鉴权」。
 *
 * 两条放行写在 {@code SecurityConfig} 的 `permitAll` 名单里（匿名面因此从 4 条变 6 条）。
 *
 * # 为什么这个类里有一个本地的 {@code @ExceptionHandler}
 *
 * 见 {@link #handleTooLarge}：上传超过 `spring.servlet.multipart.max-file-size` 时，
 * 异常在**进方法之前**就由容器抛出，落到全局兜底会被 `ErrorResponse` 分支翻成
 * `413 / 41300`——而接口契约 §63.3 要求"超过 2MB"一律 `40000`。控制器本地的处理器优先于
 * {@code @RestControllerAdvice}，所以在这里把它翻回 `40000`，全局出口那条通用规则不必改。
 */
@RestController
@RequestMapping("/api/assets")
public class AssetController {

    private static final Logger log = LoggerFactory.getLogger(AssetController.class);

    /** 默认图在 classpath 下的目录（`backend/src/main/resources/assets/defaults/`，接口契约 §63.5）。 */
    private static final String DEFAULTS_CLASSPATH_DIR = "assets/defaults/";

    /**
     * 图片缓存时长（接口契约 §63.3：`Cache-Control: public, max-age=86400`）。
     *
     * 上传图也用同一个值：`fileId` 每次上传都是新的、落盘之后**永不改写**，
     * 所以同一个 URL 的内容是恒定的，缓存一天不会有"改了图看不到"的问题。
     */
    private static final CacheControl IMAGE_CACHE = CacheControl.maxAge(1, TimeUnit.DAYS).cachePublic();

    private final AssetStorage assetStorage;

    public AssetController(AssetStorage assetStorage) {
        this.assetStorage = assetStorage;
    }

    /**
     * 读默认图（匿名）。文件名走**白名单**：不在白名单里的一律 `404 / 40400`。
     *
     * 白名单而不是"拼路径试试看"：`{fileName}` 是用户可控的，直接拼进 classpath 路径就能被
     * `../` 走到 `application.yml` 之类的文件上。白名单让这条路只能取到内置的那几张图。
     */
    @GetMapping("/defaults/{fileName}")
    public ResponseEntity<Resource> defaultImage(@PathVariable String fileName) {
        if (!DefaultAssets.isKnownDefaultFile(fileName)) {
            throw new BizException(ErrorCode.NOT_FOUND, "默认图不存在");
        }
        ClassPathResource resource = new ClassPathResource(DEFAULTS_CLASSPATH_DIR + fileName);
        if (!resource.exists()) {
            // 白名单命中但包里没有这个文件＝打包漏了资源，属于部署问题；对外仍按不存在处理
            log.error("默认图在 classpath 里缺失：{}", resource.getPath());
            throw new BizException(ErrorCode.NOT_FOUND, "默认图不存在");
        }
        return imageResponse(resource, MediaType.IMAGE_PNG);
    }

    /**
     * 地图格类型 → 默认底图 URL（匿名，D158 / 批次 134）。
     *
     * 响应 `data` 是八个码值到 URL 的映射，**顺序 = 字典 {@code MAP_CELL_TYPE} 的 sortNo 升序**
     * （{@code {"GRASS": "/api/assets/defaults/cell-grass.png", ...}}）。形状与来源见
     * {@link DefaultAssets#cellTypeImageUrls()}：那是唯一真源，本方法只做搬用。
     *
     * 为什么要有这个端点而不是让前端自己拼八条 URL：拼 URL 等于在第二处重抄「码值 → 文件名」，
     * 换图 / 改名时前端会静默碎图；而这条读路径与其它默认图一样是**只读、无归属、无隐私**的内置素材，
     * 所以同样匿名（{@code /api/assets/defaults/**} 已在 SecurityConfig 的 permitAll 名单里）。
     *
     * ⚠️ 与 `/defaults/{fileName}` 的路径不冲突：那个映射只吃一段路径、且白名单里没有
     * `cell-types` 这个名字；Spring 也会优先匹配字面量段。
     */
    @GetMapping("/defaults/cell-types")
    public ApiResponse<Map<String, String>> cellTypeImages() {
        return ApiResponse.ok(DefaultAssets.cellTypeImageUrls());
    }

    /**
     * 读上传图（匿名）。`fileId` 不匹配 `^[0-9a-f]{32}$` 或文件不存在 → `404 / 40400`。
     *
     * 两种失效给同一个答案（接口契约 §63.3）：分开就提供了一条"这个 fileId 曾经存在吗"的探测通道。
     */
    @GetMapping("/uploads/{fileId}")
    public ResponseEntity<Resource> uploadedImage(@PathVariable String fileId) {
        AssetStorage.StoredFile stored = assetStorage.findUploaded(fileId)
                .orElseThrow(() -> new BizException(ErrorCode.NOT_FOUND, "图片不存在"));
        return imageResponse(new FileSystemResource(stored.path()),
                MediaType.parseMediaType(stored.contentType()));
    }

    /**
     * 上传图片（登录即可，**任意角色**）。
     *
     * 为什么玩家也要能传：玩家要给自己建的玩家卡设立绘（`ImageUploadField` 是共用控件，
     * 见 `frontend/src/components/common/ImageUploadField.vue`）。默认素材通用规则 §25 R5 规定
     * 「上传 / 使用默认」由界面提供，所以传图能力不能按角色收紧。
     * 所以这里**不挂** {@code @PreAuthorize}——`anyRequest().authenticated()` 已经保证
     * "必须登录"，而再收紧成店家专属会把玩家挡在自己的卡外面。
     *
     * 校验顺序与错误码全在 {@link AssetStorage#store}（接口契约 §63.3 的 1→2→3，都是 `40000`）。
     */
    @PostMapping("/images")
    public ApiResponse<AssetDtos.UploadedAssetView> upload(
            @RequestParam(value = "file", required = false) MultipartFile file) {
        String fileId = assetStorage.store(file);
        return ApiResponse.ok(new AssetDtos.UploadedAssetView(AssetStorage.uploadedUrlOf(fileId)));
    }

    /**
     * **把容器的"请求体太大"翻回契约的 `40000`**（见类注释）。
     *
     * 触发条件：`spring.servlet.multipart.max-file-size` / `max-request-size`（现配 10MB）
     * 被突破。业务上的 2MB 上限由 {@link AssetStorage} 判，那是**正常路径**；
     * 这一档只兜住"大到连容器都不收"的请求——契约没有给这种情况单独的码，统一按参数不合法处理。
     */
    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResponse<Void>> handleTooLarge(MaxUploadSizeExceededException ex) {
        log.warn("上传请求超过容器上限：{}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .contentType(MediaType.APPLICATION_JSON)
                .body(ApiResponse.fail(ErrorCode.PARAM_INVALID, "图片不得超过 2MB"));
    }

    private static ResponseEntity<Resource> imageResponse(Resource resource, MediaType contentType) {
        return ResponseEntity.ok()
                .contentType(contentType)
                .cacheControl(IMAGE_CACHE)
                .body(resource);
    }
}
