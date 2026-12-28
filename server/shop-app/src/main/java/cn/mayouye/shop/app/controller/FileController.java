package cn.mayouye.shop.app.controller;

import cn.mayouye.shop.core.file.PublicFileService;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.tags.Tag;
import java.time.Duration;
import org.springframework.http.CacheControl;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * 公开静态资源读取入口（API v0.3 第 5.1 节 GAP-02）。
 * 严禁返回 visibility = PRIVATE 的私密付款凭证。
 */
@Tag(name = "Shop Public Files", description = "顾客端公开静态图片读取（GAP-02）")
@RestController
@RequestMapping("/api/shop/files")
public class FileController {

    private final PublicFileService publicFileService;

    public FileController(PublicFileService publicFileService) {
        this.publicFileService = publicFileService;
    }

    @Operation(summary = "读取公开商品图或公开收款码文件（仅 visibility=PUBLIC）")
    @GetMapping("/{fileKey}")
    public ResponseEntity<byte[]> getPublicFile(@PathVariable String fileKey) {
        return publicFileService.loadPublicFile(fileKey)
                .map(res -> ResponseEntity.ok()
                        .header("X-Content-Type-Options", "nosniff")
                        .contentType(MediaType.parseMediaType(res.contentType()))
                        .cacheControl(CacheControl.maxAge(Duration.ofHours(24)).cachePublic())
                        .body(res.content()))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }
}
