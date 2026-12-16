package com.example.oj.controller;

import com.example.oj.common.Result;
import com.example.oj.service.AcgoTeamService;
import lombok.RequiredArgsConstructor;
import org.springframework.web.bind.annotation.*;

@RestController
@RequiredArgsConstructor
@RequestMapping("/api")
public class AcgoTeamController {
    private final AcgoTeamService teams;
    public record Application(String link) {}
    public record Selection(String teamId, String groupId) {}

    @GetMapping("/teacher/acgo/teams")
    public Result<AcgoTeamService.Directory> mine() { return Result.success(teams.list(false)); }
    @GetMapping("/super-admin/acgo/teams")
    public Result<AcgoTeamService.Directory> all() { return Result.success(teams.list(true)); }
    @PostMapping("/teacher/acgo/teams")
    public Result<AcgoTeamService.Challenge> begin(@RequestBody Application body) {
        return Result.success(teams.begin(body.link()));
    }
    @PostMapping("/teacher/acgo/teams/{id}/connect")
    public Result<Void> connect(@PathVariable String id) {
        teams.connect(id);
        return Result.success(null);
    }
    @DeleteMapping("/teacher/acgo/teams/{id}")
    public Result<Void> disconnect(@PathVariable String id) {
        teams.disconnect(0,id,false);
        return Result.success(null);
    }
    @PostMapping("/super-admin/acgo/teams/{id}/verify")
    public Result<Void> verify(@PathVariable String id) {
        teams.verify(id,true);
        return Result.success(null);
    }
    @PostMapping("/teacher/acgo/teams/{id}/verify")
    public Result<Void> refresh(@PathVariable String id) {
        teams.verify(id,false);
        return Result.success(null);
    }
    @DeleteMapping("/super-admin/acgo/teams/{id}/{teacher}")
    public Result<Void> revoke(@PathVariable String id, @PathVariable long teacher) {
        teams.disconnect(teacher,id,true);
        return Result.success(null);
    }
    @GetMapping("/teacher/classes/{id}/practice/weekday")
    public Result<Integer> weekday(@PathVariable long id) {
        return Result.success(teams.weekday(id));
    }

    @PutMapping("/teacher/classes/{id}/practice/weekday")
    public Result<Void> setWeekday(@PathVariable long id, @RequestParam int weekday) {
        teams.setWeekday(id,weekday);
        return Result.success(null);
    }

    @GetMapping("/teacher/classes/{id}/practice/binding")
    public Result<AcgoTeamService.Binding> binding(@PathVariable long id) { return Result.success(teams.binding(id)); }
    @PutMapping("/teacher/classes/{id}/practice/binding")
    public Result<Void> bind(@PathVariable long id,@RequestBody Selection body) {
        teams.bind(id,body.teamId(),body.groupId());
        return Result.success(null);
    }
}
