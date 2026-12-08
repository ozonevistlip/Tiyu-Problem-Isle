package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.io.FileSystemResource;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

@Service
public class VideoFiles {
    private final Path directory;
    private final Map<String, Grant> grants = new ConcurrentHashMap<>();

    public enum Library { LESSON, EXAM }
    public record Grant(Library library, long videoId, long viewerId, Instant expiresAt) {}

    public VideoFiles(@Value("${oj.video-dir:./teaching-videos}") String directory) {
        this.directory = Path.of(directory).toAbsolutePath().normalize();
    }

    public String issue(Library library, long videoId, long viewerId) {
        Instant now = Instant.now();
        grants.values().removeIf(grant -> !grant.expiresAt().isAfter(now));
        String ticket = UUID.randomUUID().toString();
        grants.put(ticket, new Grant(library, videoId, viewerId, now.plusSeconds(3600)));
        return ticket;
    }

    public Grant redeem(Library library, String ticket) {
        Grant grant = grants.get(ticket);
        if (grant == null || grant.library() != library || !grant.expiresAt().isAfter(Instant.now())) {
            throw new BusinessException(ErrorCode.FORBIDDEN, "播放凭证无效或已过期");
        }
        return grant;
    }

    public String store(MultipartFile file) throws IOException {
        if (file.isEmpty() || file.getSize() > 500L * 1024 * 1024) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请选择不超过 500 MB 的视频文件");
        }
        String mime = file.getContentType();
        if (mime == null || mime.length() > 100 || !mime.matches("video/[a-zA-Z0-9.+_-]+")) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "只能上传视频文件");
        }
        Files.createDirectories(directory);
        String key = UUID.randomUUID().toString();
        try {
            file.transferTo(directory.resolve(key));
        } catch (IOException | RuntimeException ex) {
            delete(key);
            throw ex;
        }
        return key;
    }

    public void delete(String key) throws IOException {
        Files.deleteIfExists(path(key));
    }

    private Path path(String key) {
        Path file = directory.resolve(key).normalize();
        if (!directory.equals(file.getParent())) throw new BusinessException(ErrorCode.NOT_FOUND);
        return file;
    }

    public ResponseEntity<FileSystemResource> stream(String key, String mime) {
        Path file = path(key);
        if (!Files.isRegularFile(file)) throw new BusinessException(ErrorCode.NOT_FOUND, "视频文件不存在");
        return ResponseEntity.ok().header(HttpHeaders.CONTENT_DISPOSITION, "inline")
                .header(HttpHeaders.CACHE_CONTROL, "private, no-store")
                .header("Referrer-Policy", "no-referrer")
                .contentType(MediaType.parseMediaType(mime))
                .body(new FileSystemResource(file));
    }
}
