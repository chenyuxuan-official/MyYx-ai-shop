package cn.mayouye.shop.core.file;

import cn.mayouye.shop.infra.persistence.entity.FileAssetEntity;
import cn.mayouye.shop.infra.persistence.mapper.FileAssetMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Optional;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 公开文件读取服务（API v0.3 第 5.1 节 GAP-02）。
 * 安全红线：严禁读取 visibility != PUBLIC 的私密文件，且严格防路径穿越。
 */
@Service
public class PublicFileService {

    public record PublicFileResource(String fileKey, String contentType, byte[] content) {}

    private final FileAssetMapper fileAssetMapper;
    private final Path localStorageRoot;

    public PublicFileService(
            FileAssetMapper fileAssetMapper,
            @Value("${shop.storage.local-root:./data/uploads}") String localRoot) {
        this.fileAssetMapper = fileAssetMapper;
        this.localStorageRoot = Path.of(localRoot).toAbsolutePath().normalize();
    }

    public Path localStorageRoot() {
        return localStorageRoot;
    }

    public Optional<PublicFileResource> loadPublicFile(String fileKey) {
        if (fileKey == null || fileKey.isBlank() || !fileKey.matches("[A-Za-z0-9._-]{1,128}")) {
            return Optional.empty();
        }
        FileAssetEntity asset = fileAssetMapper.selectOne(new LambdaQueryWrapper<FileAssetEntity>()
                .eq(FileAssetEntity::getFileKey, fileKey.trim())
                .eq(FileAssetEntity::getVisibility, "PUBLIC")
                .last("LIMIT 1"));
        if (asset == null) {
            return Optional.empty();
        }
        if (!"LOCAL".equalsIgnoreCase(asset.getStorageProvider())) {
            return Optional.empty();
        }
        if (asset.getContentType() == null
                || !Set.of("image/png", "image/jpeg", "image/webp", "image/gif").contains(asset.getContentType())
                || "PAYMENT_PROOF".equals(asset.getBizType())) {
            return Optional.empty();
        }
        try {
            Path root = localStorageRoot.toRealPath();
            Path relative = Path.of(asset.getStoragePath());
            if (relative.isAbsolute() || !root.resolve(relative).normalize().startsWith(root)) {
                return Optional.empty();
            }
            Path resolved = root.resolve(relative).toRealPath();
            if (!resolved.startsWith(root) || !Files.isRegularFile(resolved)) {
                return Optional.empty();
            }
            return Optional.of(new PublicFileResource(asset.getFileKey(), asset.getContentType(), Files.readAllBytes(resolved)));
        } catch (IOException | java.nio.file.InvalidPathException ex) {
            return Optional.empty();
        }
    }
}
