package com.example.oj.controller;

import com.example.oj.common.Result;
import com.example.oj.service.AcgoSyncService;
import com.example.oj.utils.UserContext;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

import java.util.Map;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api/super-admin/acgo-sync")
public class AcgoSyncController {
    private final AcgoSyncService sync;
    public record Controls(@NotNull Boolean paused, int intervalMs, int memberMs, int restSeconds) {}

    @GetMapping
    public Result<Map<String,Object>> monitor() {
        UserContext.requireSuperAdmin();
        return Result.success(sync.monitor());
    }

    @PutMapping
    public Result<Void> configure(@Valid @RequestBody Controls body) {
        UserContext.requireSuperAdmin();
        sync.configure(body.paused(),body.intervalMs(),body.memberMs(),body.restSeconds());
        return Result.success(null);
    }
}
