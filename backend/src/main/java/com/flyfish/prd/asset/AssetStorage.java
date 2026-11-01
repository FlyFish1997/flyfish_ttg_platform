package com.flyfish.prd.asset;

import com.flyfish.prd.common.BizException;
import com.flyfish.prd.common.ErrorCode;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.UUID;

/**
 * 上传图的**落盘与取盘唯一实现**（批次 63，契约 §1.2）。
 *
 * 两件事分开写在这里而不是塞进控制器：校验顺序（契约 §1.2 的 1→2→3）与「文件叫什么名字」
 * 都是这条路上**会被测试逐条盯住的行为**，放在一个可被 servlet 层之外直接调用的类里，
 * 控制器就只剩下"收请求、回 URL"。
 *
 * # 文件名 = 32 位小写十六进制的 `fileId`，**不含扩展名语义**
 *
 * 盘上存的是 `<fileId>.<ext>`，`ext` 由 `Content-Type` 决定（png / jpg / webp，契约 §1.2 第 4 条）。
 * 对外 URL 只带 `<fileId>`、不带扩展名：这样"扩展名"是**存储细节**，
 * 而不是前端要拼进 URL 的契约（前端只认 `url` 这一个字段）。
 *
 * 取盘时按 `png → jpg → webp` 的固定顺序试三个候选名：一个 `fileId` 只可能有一个落点，
 * 顺序只是让结果确定，不承担语义。
 */
@Component
public class AssetStorage {

    /** 契约 §1.2 第 2 条：单文件上限 2MB。 */
    public static final long MAX_FILE_BYTES = 2L * 1024 * 1024;

    /** `fileId` 的形状（契约 §1.1）。不合形状一律当作"不存在"，不做任何路径拼接。 */
    private static final String FILE_ID_PATTERN = "^[0-9a-f]{32}$";

    /**
     * 允许的 `Content-Type` → 落盘扩展名（契约 §1.2 第 3 / 4 条）。
     *
     * 用**白名单**而不是"以 image/ 开头就收"：上传目录里的文件会被原样回给任何匿名读者，
     * 收 `image/svg+xml` 就等于允许往站内存一个可内嵌脚本的文档。
     */
    private static final List<AllowedType> ALLOWED_TYPES = List.of(
            new AllowedType("image/png", "png", "image/png"),
            new AllowedType("image/jpeg", "jpg", "image/jpeg"),
            new AllowedType("image/webp", "webp", "image/webp"));

    private final AssetsProperties properties;

    public AssetStorage(AssetsProperties properties) {
        this.properties = properties;
    }

    /**
     * 校验并落盘，返回新分配的 `fileId`。
     *
     * 校验顺序就是契约 §1.2 的顺序，**顺序本身是判据**（同一条 `40000` 对应多处问题时，
     * 先报哪一条由契约固定）：
     * <ol>
     *   <li>文件缺失或 `size == 0` → `40000`；</li>
     *   <li>`size > 2MB` → `40000`；</li>
     *   <li>`Content-Type` 不在白名单 → `40000`；</li>
     *   <li>落盘，扩展名由 `Content-Type` 决定。</li>
     * </ol>
     *
     * 目录**首次上传时才建**（契约 §1.2 末段）：启动时就建会在每次启动留一个空目录，
     * 而测试库路径与开发库不同，那些空目录只会变成垃圾。
     */
    public String store(MultipartFile file) {
        // 第 1 条：没有文件，或者是一个 0 字节的空文件
        if (file == null || file.isEmpty() || file.getSize() == 0) {
            throw new BizException(ErrorCode.PARAM_INVALID, "请选择要上传的图片文件");
        }

        // 第 2 条：超过 2MB
        if (file.getSize() > MAX_FILE_BYTES) {
            throw new BizException(ErrorCode.PARAM_INVALID, "图片不得超过 2MB");
        }

        // 第 3 条：媒体类型不在白名单
        AllowedType type = allowedTypeOf(file.getContentType());
        if (type == null) {
            throw new BizException(ErrorCode.PARAM_INVALID,
                    "只支持 image/png、image/jpeg、image/webp 三种图片");
        }

        // 第 4 条：落盘。主键风格与项目其它主键一致：UUID 去掉横杠正好 32 位小写十六进制
        String fileId = UUID.randomUUID().toString().replace("-", "");
        Path target = uploadDir().resolve(fileId + "." + type.extension());
        try {
            Files.createDirectories(target.getParent());
            try (InputStream in = file.getInputStream()) {
                Files.copy(in, target, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            // 磁盘问题不是调用方的错，所以不吞成 40000：交给统一兜底（500/50000）并留痕
            throw new IllegalStateException("图片落盘失败：" + target, e);
        }
        return fileId;
    }

    /** 上传图的对外 URL（契约 §1.1）。 */
    public static String uploadedUrlOf(String fileId) {
        return DefaultAssets.UPLOADS_PREFIX + fileId;
    }

    /**
     * 按 `fileId` 找回已经落盘的文件；形状不对或文件不存在都返回空。
     *
     * 这两个失效共用一个结果，是契约 §1.2 的要求（都答 `404/40400`）：
     * 分开就等于给了一条"这个 fileId 曾经存在过吗"的探测通道。
     *
     * 形状检查是**先做的**，而且靠正则而不是靠"拼出来试试看"：路径里永远只会拼进
     * 32 位十六进制，于是 `../` 这类值在拼接之前就被挡掉了。
     */
    public Optional<StoredFile> findUploaded(String fileId) {
        if (fileId == null || !fileId.matches(FILE_ID_PATTERN)) {
            return Optional.empty();
        }
        for (AllowedType type : ALLOWED_TYPES) {
            Path candidate = uploadDir().resolve(fileId + "." + type.extension());
            if (Files.isRegularFile(candidate)) {
                return Optional.of(new StoredFile(candidate, type.contentType()));
            }
        }
        return Optional.empty();
    }

    private Path uploadDir() {
        return Path.of(properties.getUploadDir()).toAbsolutePath().normalize();
    }

    private static AllowedType allowedTypeOf(String contentType) {
        if (contentType == null || contentType.isBlank()) {
            return null;
        }
        // 浏览器有时会带 `; charset=...`，按分号截断再比；比较用大小写无关
        String normalized = contentType.split(";")[0].trim().toLowerCase(Locale.ROOT);
        return ALLOWED_TYPES.stream()
                .filter(type -> type.mimeType().equals(normalized))
                .findFirst()
                .orElse(null);
    }

    /** 落盘/取盘的结果：盘上路径 + 响应用的内容类型。 */
    public record StoredFile(Path path, String contentType) {
    }

    /** 一条白名单项：请求里的 MIME → 落盘扩展名 → 响应头里回的 MIME。 */
    private record AllowedType(String mimeType, String extension, String responseContentType) {

        String contentType() {
            return responseContentType;
        }
    }
}
