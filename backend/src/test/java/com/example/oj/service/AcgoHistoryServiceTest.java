package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.controller.AcgoHistoryController;
import com.example.oj.utils.LoginUser;
import com.example.oj.utils.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import org.springframework.test.util.ReflectionTestUtils;

import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

// Optional MySQL smoke test. Temporary tables on one connection shadow both application tables.
class AcgoHistoryServiceTest {
    @Test
    void previousWeekdayAndInclusiveCaptureTime() throws Exception {
        var end = java.time.LocalDateTime.of(2026, 1, 1, 10, 15, 0);
        for (int weekday = 1; weekday <= 7; weekday++) {
            var start = AcgoHistoryService.weekStart(end, weekday);
            assertEquals(weekday, start.getDayOfWeek().getValue());
            assertTrue(start.isBefore(end.toLocalDate()) && !start.isBefore(end.toLocalDate().minusDays(7)));
        }
        assertEquals("2025-12-31",AcgoHistoryService.weekStart(end,3).toString());
        var start = AcgoHistoryService.weekStart(end, 4);
        assertEquals("2025-12-25", start.toString());
        var member = new AcgoHistoryService.Member("7", "test", "",
                new AcgoHistoryService.ResultRow(start,end.toLocalDate(),end,3,2,4,3,3,3));
        var records = new ObjectMapper().readTree("""
                [{"day":"2025-12-24","time":"23:59:59","question":"1","source":"个人"},
                 {"day":"2025-12-25","time":"00:00:00","question":"2","source":"个人及作业"},
                 {"day":"2026-01-01","time":"10:15:00","question":"2","source":"作业"},
                 {"day":"2026-01-01","time":"10:15:01","question":"3","source":"个人"}]
                """);
        var row = AcgoHistoryService.summarizeWeek(member,start,records);
        assertEquals(1,row.personal());
        assertEquals(2,row.homework());
        assertEquals(2,row.records().size());
        assertEquals(1,row.solved());
        assertEquals(2,row.days());
    }

    @Test
    @EnabledIfEnvironmentVariable(named = "ACGO_TEST_MYSQL_USER", matches = ".+")
    void streamTeamThenRefreshOneMember() throws Exception {
        String port = System.getenv().getOrDefault("ACGO_TEST_MYSQL_PORT", "3306");
        var source = new SingleConnectionDataSource("jdbc:mysql://localhost:" + port + "/cppkid_oj",
                System.getenv("ACGO_TEST_MYSQL_USER"), System.getenv("MYSQL_PWD"), true);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        var body = new AtomicReference<String>();
        try {
            var db = new JdbcTemplate(source);
            for (String table : new String[]{"acgo_sync_record","acgo_sync_progress","acgo_sync_log","acgo_sync_roster","acgo_homework_cache","acgo_history_job", "acgo_pass_member", "acgo_teacher_team", "acgo_question"}) {
                db.execute("CREATE TEMPORARY TABLE tmp_" + table + " LIKE " + table);
                db.execute("CREATE TEMPORARY TABLE " + table + " LIKE tmp_" + table);
            }
            db.update("INSERT INTO acgo_teacher_team(teacher_id,team_id,state,requested_at) VALUES(1,'123','APPROVED',NOW())");
            server.createContext("/history/123~all/", exchange -> {
                byte[] data = body.get().getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(200, data.length);
                try (var stream = exchange.getResponseBody()) { stream.write(data); }
            });
            server.start();
            var history = new AcgoHistoryService(db, new ObjectMapper(), new AcgoSyncService(db,new ObjectMapper()));
            ReflectionTestUtils.setField(history, "port", server.getAddress().getPort());
            ReflectionTestUtils.setField(history, "token", "test-only");
            var controller = new AcgoHistoryController(mock(AcgoPracticeService.class), history);
            UserContext.set(new LoginUser(1L, "SUPER_ADMIN", "test"));
            var period = controller.overview(null,"123").getData().period();
            String roster = "{\"roster\":[{\"id\":\"7\",\"nickname\":\"甲\"},{\"id\":\"8\"}]}\n";
            String one = """
                    {"member":{"id":"7","personal":1,"team":1,"tried":1,"solved":1,"records":[{"day":"%s","passed":true,"id":"100","question":"42"}]}}
                    """.formatted(period.from());
            String two = """
                    {"member":{"id":"8","personal":0,"team":0,"tried":0,"solved":0,"records":[]}}
                    """;
            String done = "{\"done\":true}\n";
            body.set(roster + one + two + done);
            controller.submit(null, "123", new AcgoHistoryController.Request("all"));
            assertThrows(BusinessException.class, () -> history.submit("team:123", "all"));
            assertTrue(history.runNext());
            var view = history.overview("team:123");
            assertEquals("SUCCESS", view.job().state());
            assertEquals(2, view.job().processed());
            assertEquals("甲", view.members().get(0).nickname());
            assertEquals(1, view.members().get(0).result().activeDays());
            assertThrows(BusinessException.class, () -> history.submit("team:123", "9"));
            assertThrows(BusinessException.class, () -> history.details("1-0066", "7"));
            body.set(roster + one.replace(period.from().toString(), period.through().toString()) + done);
            history.submit("team:123", "7");
            assertTrue(history.runNext());
            assertEquals(1, history.overview("team:123").job().processed());
            assertEquals(period.through().toString(), history.details("team:123", "7").get(0).get("day").asText());
            assertTrue(history.details("team:123", "8").isEmpty());
            body.set(roster + one.replace("\"team\":1", "\"team\":null") + done);
            history.submit("team:123", "7");
            assertTrue(history.runNext());
            assertEquals("PARTIAL", history.overview("team:123").job().state());
            assertEquals(period.through().toString(), history.details("team:123", "7").get(0).get("day").asText());
            var json = new ObjectMapper();
            var members = json.readTree(roster).get("roster");
            var archive = json.createArrayNode();
            archive.add(json.readTree(one).get("member")).add(json.readTree(two).get("member"));
            history.reconcile("team:123", period.through(), members, archive);
            history.reconcile("team:123", period.through(), members, archive);
            assertEquals(2, db.queryForObject("SELECT COUNT(*) FROM acgo_pass_member", Integer.class));
            assertEquals(1, history.details("team:123", "7").size());
            assertEquals(period.from().toString(), history.details("team:123", "7").get(0).path("day").asText());
            assertEquals(1, history.overview("team:123").members().get(0).result().solved());
            db.update("UPDATE acgo_pass_member SET captured_at='2026-12-17 10:00:00' WHERE member_id='7'");
            db.update("UPDATE acgo_pass_member SET captured_at='2026-12-01 10:00:00' WHERE member_id='8'");
            var weekly = history.weekly("team:123",1);
            assertEquals("2026-12-14",weekly.start().toString());
            assertEquals(0,weekly.members().get(0).personal());
            assertNull(weekly.members().get(1).personal());
            assertThrows(BusinessException.class, () -> history.weekly("team:123",8));
        } finally {
            UserContext.clear();
            source.destroy();
            server.stop(0);
        }
    }
}
