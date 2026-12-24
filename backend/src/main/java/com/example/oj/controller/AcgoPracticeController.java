package com.example.oj.controller;

import com.example.oj.common.Result;
import com.example.oj.service.AcgoPracticeService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class AcgoPracticeController {
    private static final String PRACTICE = "/teacher/classes/{classId}/practice";
    private final AcgoPracticeService practice;

    public record Toggle(@NotNull Boolean enabled) {}

    @GetMapping(PRACTICE + "/papers")
    public Result<AcgoPracticeService.PaperReport> papers(@PathVariable long classId) {
        return Result.success(practice.papers(classId));
    }

    @PutMapping(PRACTICE + "/papers/schedule")
    public Result<Void> schedulePapers(@PathVariable long classId, @Valid @RequestBody Toggle body) {
        practice.togglePapers(classId, body.enabled());
        return Result.success(null);
    }

    @PostMapping(PRACTICE + "/papers")
    public Result<Void> refreshPapers(@PathVariable long classId, @RequestParam(required=false) LocalDate day,
                                      @RequestParam(required=false) String member) {
        practice.refreshPapers(classId, day, member);
        return Result.success(null);
    }

    @GetMapping(PRACTICE)
    public Result<AcgoPracticeService.Report> report(@PathVariable long classId, @RequestParam(required = false) LocalDate day) {
        return Result.success(practice.report(classId, day));
    }

    @PutMapping(PRACTICE)
    public Result<Void> toggle(@PathVariable long classId, @Valid @RequestBody Toggle body) {
        practice.toggle(classId, body.enabled());
        return Result.success(null);
    }

    @PostMapping(PRACTICE + "/refresh")
    public Result<Void> refresh(@PathVariable long classId, @RequestParam LocalDate day,
                                @RequestParam(required=false) String member) {
        practice.refresh(classId, day, member);
        return Result.success(null);
    }
}
