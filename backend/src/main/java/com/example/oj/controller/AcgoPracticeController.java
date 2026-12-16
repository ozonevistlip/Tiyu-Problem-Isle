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
    public Result<Void> refresh(@PathVariable long classId, @RequestParam LocalDate day) {
        practice.refresh(classId, day);
        return Result.success(null);
    }
}
