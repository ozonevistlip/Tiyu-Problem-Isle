package com.example.oj.controller;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import com.example.oj.common.Result;
import com.example.oj.entity.ExamVideo;
import com.example.oj.entity.ExamVideoType;
import com.example.oj.entity.User;
import com.example.oj.mapper.ExamVideoMapper;
import com.example.oj.mapper.ExamVideoTypeMapper;
import com.example.oj.mapper.UserMapper;
import com.example.oj.service.VideoFiles;
import com.example.oj.utils.UserContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.RequiredArgsConstructor;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.example.oj.service.VideoFiles.Library.EXAM;

@RestController
@RequestMapping("/api/exam-videos")
@RequiredArgsConstructor
public class ExamVideoController {
    private static final Set<String> VIEWERS = Set.of("student", "teacher", "SUPER_ADMIN");
    private final ExamVideoTypeMapper types;
    private final ExamVideoMapper videos;
    private final UserMapper users;
    private final VideoFiles files;

    public record Category(@NotBlank @Size(max = 100) String name) {}
    public record Rename(@NotBlank @Size(max = 150) String title) {}

    @GetMapping("/types")
    public Result<List<ExamVideoType>> listTypes() {
        requireViewer();
        return Result.success(types.selectList(new LambdaQueryWrapper<ExamVideoType>().orderByAsc(ExamVideoType::getName)));
    }

    @PostMapping("/types")
    public Result<ExamVideoType> createType(@Valid @RequestBody Category request) {
        UserContext.requireSuperAdmin();
        ExamVideoType type = new ExamVideoType();
        type.setName(request.name().strip());
        try {
            types.insert(type);
        } catch (DuplicateKeyException ex) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "该视频类型已存在");
        }
        return Result.success(type);
    }

    @GetMapping
    public Result<List<ExamVideo>> list() {
        requireViewer();
        return Result.success(videos.selectList(new LambdaQueryWrapper<ExamVideo>()
                .orderByDesc(ExamVideo::getExamYear, ExamVideo::getId)));
    }

    @PostMapping(consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public Result<ExamVideo> upload(@RequestParam Long typeId, @RequestParam int year,
                                    @RequestParam String title, @RequestPart MultipartFile file) throws IOException {
        UserContext.requireSuperAdmin();
        if (types.selectById(typeId) == null || year < 1000 || year > 9999) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请选择有效的赛考类型和四位年份");
        }
        title = title.strip();
        if (title.isEmpty() || title.length() > 150) throw new BusinessException(ErrorCode.PARAM_ERROR, "视频名称须为 1 至 150 个字符");
        ExamVideo video = new ExamVideo();
        video.setTitle(title);
        video.setTypeId(typeId);
        video.setExamYear(year);
        video.setMimeType(file.getContentType());
        video.setFilePath(files.store(file));
        try {
            videos.insert(video);
        } catch (RuntimeException ex) {
            files.delete(video.getFilePath());
            throw ex;
        }
        return Result.success(video);
    }

    @PutMapping("/{id}/title")
    public Result<Void> rename(@PathVariable Long id, @Valid @RequestBody Rename request) {
        UserContext.requireSuperAdmin();
        ExamVideo video = requireVideo(id);
        video.setTitle(request.title().strip());
        videos.updateById(video);
        return Result.success(null);
    }

    @GetMapping("/{id}/ticket")
    public Result<Map<String, String>> ticket(@PathVariable Long id) {
        requireViewer();
        requireVideo(id);
        return Result.success(Map.of("ticket", files.issue(EXAM, id, UserContext.userId())));
    }

    @GetMapping("/stream/{ticket}")
    public ResponseEntity<FileSystemResource> stream(@PathVariable String ticket) {
        var grant = files.redeem(EXAM, ticket);
        User viewer = users.selectById(grant.viewerId());
        if (viewer == null || !Integer.valueOf(1).equals(viewer.getStatus()) || !VIEWERS.contains(viewer.getRole())) {
            throw new BusinessException(ErrorCode.FORBIDDEN);
        }
        ExamVideo video = requireVideo(grant.videoId());
        return files.stream(video.getFilePath(), video.getMimeType());
    }

    private void requireViewer() {
        if (!VIEWERS.contains(UserContext.role())) throw new BusinessException(ErrorCode.FORBIDDEN);
    }

    private ExamVideo requireVideo(long id) {
        ExamVideo video = videos.selectById(id);
        if (video == null) throw new BusinessException(ErrorCode.NOT_FOUND, "视频不存在");
        return video;
    }
}
