package com.flyfish.prd.aicenter;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.FileAlreadyExistsException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;

/**
 * AI 中心鉴权 Token 的 AES-256-GCM 加解密（AAD 绑定配置行主键，平台级固定为 {@code PLATFORM}）。
 *
 * <p><b>密钥来源（不得是公开默认值）：</b>
 * <ol>
 *   <li>优先使用配置项 {@code app.ai-center.token-key}（环境变量 {@code APP_AI_CENTER_TOKEN_KEY}，
 *       Base64 或至少 32 字节的原始串）；</li>
 *   <li>未配置时，在 {@code app.ai-center.token-key-file}（默认 {@code ./data/ai-center-token.key}，
 *       属 gitignore 的运行期数据目录）首次加密时用 {@link SecureRandom} 生成 256 位随机主密钥并落盘，
 *       之后重启复用；文件权限在支持的平台上收紧为仅属主可读写。</li>
 * </ol>
 * 两种来源都经 HMAC-SHA256 派生出独立的 32 字节 AES 密钥，因此不会直接拿 JWT 密钥或任何公开默认值加密。
 * 更换密钥会导致旧密文无法解密，需要管理员重新保存 Token。
 */
@Component
public class AiCenterTokenCrypto {

    private static final String CIPHER_PREFIX = "v1:";
    // 密钥派生与 AAD 标签保持既有值，确保项目更名后旧密文仍可解密。
    private static final String KEY_DERIVATION_LABEL = "flyfish-prd:ai-center-token-key:v1";
    private static final String AAD_PREFIX = "flyfish-prd:ai-center-token:v1:";
    private static final int IV_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final String configuredKey;
    private final Path keyFile;
    private final SecureRandom secureRandom = new SecureRandom();
    private volatile byte[] encryptionKey;

    public AiCenterTokenCrypto(
            @Value("${app.ai-center.token-key:}") String configuredKey,
            @Value("${app.ai-center.token-key-file:./data/ai-center-token.key}") String keyFile) {
        this.configuredKey = configuredKey == null ? "" : configuredKey.trim();
        this.keyFile = Path.of(keyFile == null || keyFile.isBlank() ? "./data/ai-center-token.key" : keyFile)
                .toAbsolutePath().normalize();
    }

    /** 加密并返回带版本前缀的密文串：{@code v1:Base64(IV | ciphertext+tag)}。 */
    public String encrypt(String adminId, String plaintext) {
        try {
            byte[] iv = new byte[IV_BYTES];
            secureRandom.nextBytes(iv);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(encryptionKey(), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(adminId));
            byte[] encrypted = cipher.doFinal(plaintext.getBytes(StandardCharsets.UTF_8));
            byte[] envelope = ByteBuffer.allocate(iv.length + encrypted.length)
                    .put(iv).put(encrypted).array();
            return CIPHER_PREFIX + Base64.getEncoder().encodeToString(envelope);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalStateException("AI 中心鉴权 Token 加密失败", e);
        }
    }

    /** 解密；任何格式、认证或密钥错误都转成不含敏感内容的失败。 */
    public String decrypt(String adminId, String cipherText) {
        if (cipherText == null || !cipherText.startsWith(CIPHER_PREFIX)) {
            throw new IllegalArgumentException("AI 中心鉴权 Token 密文格式不支持");
        }
        try {
            byte[] envelope = Base64.getDecoder().decode(cipherText.substring(CIPHER_PREFIX.length()));
            if (envelope.length <= IV_BYTES + TAG_BITS / 8) {
                throw new IllegalArgumentException("AI 中心鉴权 Token 密文长度非法");
            }
            byte[] iv = java.util.Arrays.copyOfRange(envelope, 0, IV_BYTES);
            byte[] encrypted = java.util.Arrays.copyOfRange(envelope, IV_BYTES, envelope.length);
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(encryptionKey(), "AES"),
                    new GCMParameterSpec(TAG_BITS, iv));
            cipher.updateAAD(aad(adminId));
            return new String(cipher.doFinal(encrypted), StandardCharsets.UTF_8);
        } catch (GeneralSecurityException | RuntimeException e) {
            throw new IllegalArgumentException("AI 中心鉴权 Token 解密失败", e);
        }
    }

    private static byte[] aad(String adminId) {
        return (AAD_PREFIX + adminId).getBytes(StandardCharsets.UTF_8);
    }

    private byte[] encryptionKey() {
        byte[] key = encryptionKey;
        if (key != null) {
            return key;
        }
        synchronized (this) {
            if (encryptionKey == null) {
                byte[] material = configuredKey.isEmpty() ? loadOrCreateFileMaterial() : parseConfiguredKey(configuredKey);
                try {
                    Mac mac = Mac.getInstance("HmacSHA256");
                    mac.init(new SecretKeySpec(material, "HmacSHA256"));
                    encryptionKey = mac.doFinal(KEY_DERIVATION_LABEL.getBytes(StandardCharsets.UTF_8));
                } catch (GeneralSecurityException e) {
                    throw new IllegalStateException("AI 中心 Token 加密密钥派生失败", e);
                }
            }
            return encryptionKey;
        }
    }

    private static byte[] parseConfiguredKey(String value) {
        try {
            byte[] decoded = Base64.getDecoder().decode(value);
            if (decoded.length >= 32) {
                return decoded;
            }
        } catch (IllegalArgumentException ignored) {
            // 不是 Base64 时按原始 UTF-8 串处理
        }
        byte[] raw = value.getBytes(StandardCharsets.UTF_8);
        if (raw.length < 32) {
            throw new IllegalStateException("app.ai-center.token-key 至少需要 32 字节（或 Base64 编码的 32 字节随机串）");
        }
        return raw;
    }

    private byte[] loadOrCreateFileMaterial() {
        try {
            if (!Files.exists(keyFile)) {
                Path parent = keyFile.getParent();
                if (parent != null) {
                    Files.createDirectories(parent);
                }
                byte[] generated = new byte[32];
                secureRandom.nextBytes(generated);
                String encoded = Base64.getEncoder().encodeToString(generated) + System.lineSeparator();
                try {
                    Files.writeString(keyFile, encoded, StandardCharsets.US_ASCII,
                            StandardOpenOption.CREATE_NEW, StandardOpenOption.WRITE);
                    try {
                        Files.setPosixFilePermissions(keyFile, PosixFilePermissions.fromString("rw-------"));
                    } catch (UnsupportedOperationException | IOException ignored) {
                        // Windows 等非 POSIX 文件系统：目录由运行账号私有数据目录保护
                    }
                } catch (FileAlreadyExistsException race) {
                    // 并发生成：读取另一个实例写好的那一份
                }
            }
            byte[] material = Base64.getDecoder().decode(Files.readString(keyFile, StandardCharsets.US_ASCII).trim());
            if (material.length != 32) {
                throw new IllegalStateException("AI 中心 Token 密钥文件损坏：需要 32 字节 Base64 随机主密钥");
            }
            return material;
        } catch (IOException | IllegalArgumentException e) {
            throw new IllegalStateException("无法读取或创建 AI 中心 Token 密钥文件：" + keyFile
                    + "（可通过 APP_AI_CENTER_TOKEN_KEY 提供显式密钥）", e);
        }
    }
}
