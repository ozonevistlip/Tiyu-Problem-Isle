package com.example.oj.controller;

import com.example.oj.common.BusinessException;
import com.example.oj.common.ErrorCode;
import com.example.oj.common.Result;
import com.example.oj.service.AcgoHistoryService;
import com.example.oj.service.AcgoPracticeService;
import com.example.oj.utils.UserContext;
import com.fasterxml.jackson.databind.JsonNode;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping({"/api/super-admin/acgo/{teamId}/history", "/api/teacher/classes/{classId}/practice/history"})
public class AcgoHistoryController {
    private final AcgoPracticeService practice;
    private final AcgoHistoryService history;
    public record Request(String target) {}

    private String scope(Long classId, String teamId, boolean start) {
        if (classId == null) {
            UserContext.requireSuperAdmin();
            return history.adminScope(teamId);
        }
        if (start) UserContext.requireTeacher();
        String suffix = practice.readableClassSuffix(classId);
        if (suffix == null || start && !practice.report(classId, null).enabled()) {
            throw new BusinessException(ErrorCode.PARAM_ERROR, "请绑定团队分组并开启抓取");
        }
        return classId + "-" + suffix;
    }

    @GetMapping
    public Result<AcgoHistoryService.Overview> overview(@PathVariable(required = false) Long classId, @PathVariable(required = false) String teamId) {
        return Result.success(history.overview(scope(classId, teamId, false)));
    }

    @PostMapping
    public Result<Void> submit(@PathVariable(required = false) Long classId, @PathVariable(required = false) String teamId, @RequestBody Request request) {
        history.submit(scope(classId, teamId, true), request.target());
        practice.dispatch();
        return Result.success(null);
    }

    @GetMapping("/weekly")
    public Result<AcgoHistoryService.Weekly> weekly(@PathVariable(required = false) Long classId,
                                                     @PathVariable(required = false) String teamId,
                                                     @RequestParam int weekday) {
        return Result.success(history.weekly(scope(classId, teamId, false), weekday));
    }

    @GetMapping("/{memberId}")
    public Result<JsonNode> details(@PathVariable(required = false) Long classId, @PathVariable(required = false) String teamId, @PathVariable String memberId) {
        return Result.success(history.details(scope(classId, teamId, false), memberId));
    }
}
