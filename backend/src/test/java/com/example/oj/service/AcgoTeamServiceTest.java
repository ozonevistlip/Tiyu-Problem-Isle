package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.mapper.ClassGroupMapper;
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
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import com.example.oj.entity.ClassGroup;

class AcgoTeamServiceTest {
    @Test
    @EnabledIfEnvironmentVariable(named="ACGO_TEST_MYSQL_USER", matches=".+")
    void grantsAndBatchAreIsolatedByTeamAndBinding() throws Exception {
        String port = System.getenv().getOrDefault("ACGO_TEST_MYSQL_PORT", "3306");
        var source = new SingleConnectionDataSource("jdbc:mysql://localhost:" + port + "/cppkid_oj",
                System.getenv("ACGO_TEST_MYSQL_USER"), System.getenv("MYSQL_PWD"), true);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var db = new JdbcTemplate(source);
        var json = new ObjectMapper();
        var teams = new AcgoTeamService(db,json);
        var sync = new AcgoSyncService(db,json);
        var history = new AcgoHistoryService(db,json,sync);
        var classes = mock(ClassGroupMapper.class);
        when(classes.selectById(11L)).thenReturn(ClassGroup.builder().teacherId(1L).status(1).build());
        var practice = new AcgoPracticeService(classes,db,json,history,sync);
        try {
            for (String table : new String[]{"acgo_sync_repair","acgo_sync_record","acgo_sync_progress","acgo_sync_log","acgo_sync_roster","acgo_homework_cache","user","class_group","acgo_team","acgo_teacher_team","acgo_class_binding",
                    "acgo_paper_snapshot","acgo_paper_schedule","acgo_week_start","acgo_tracking","acgo_history_job","acgo_pass_member","acgo_snapshot","acgo_run","acgo_question"}) {
                db.execute("CREATE TEMPORARY TABLE tmp_" + table + " LIKE `" + table + "`");
                db.execute("CREATE TEMPORARY TABLE `" + table + "` LIKE tmp_" + table);
            }
            db.update("INSERT INTO `user`(id,username,password_hash,role) VALUES(1,'testA','-','teacher'),(2,'testB','-','teacher')");
            db.update("INSERT INTO class_group(id,teacher_id,class_name) VALUES(11,1,'weekend'),(12,1,'summer'),(13,2,'weekend')");
            db.update("""
                    INSERT INTO acgo_team VALUES('88','A',2,'[{"id":"7"},{"id":"8"}]',NOW()),
                    ('99','B',1,'[{"id":"7"}]',NOW())
                    """);
            var teacher = new LoginUser(1L,"teacher","test");
            var admin = new LoginUser(3L,"SUPER_ADMIN","test");
            UserContext.set(teacher);
            teams.setWeekday(11,5);
            teams.setWeekday(11,3);
            assertEquals(3,teams.weekday(11));
            UserContext.set(admin);
            assertEquals(3,teams.weekday(11));
            assertThrows(BusinessException.class, () -> teams.setWeekday(11, 2));
            UserContext.set(teacher);
            assertEquals(1,teams.weekday(12));
            assertThrows(BusinessException.class,()->teams.setWeekday(13,3));
            assertThrows(BusinessException.class,()->teams.setWeekday(11,8));
            var challenge = teams.begin("https://www.acgo.cn/team/88");
            var proof = new java.util.concurrent.atomic.AtomicReference<>("wrong");
            server.createContext("/inspect/88", exchange -> {
                var info = json.createObjectNode().put("teamId","88").put("name","A").put("count",2);
                var groups = info.putArray("groups");
                groups.addObject().put("id","7").put("name","class");
                groups.addObject().put("id","8").put("name","summer");
                groups.addObject().put("id","9").put("name",proof.get()).put("count",0);
                var data = json.writeValueAsBytes(info);
                exchange.sendResponseHeaders(200,data.length);
                try (var out = exchange.getResponseBody()) { out.write(data); }
            });
            server.start();
            ReflectionTestUtils.setField(teams,"port",server.getAddress().getPort());
            ReflectionTestUtils.setField(teams,"token","x".repeat(32));
            assertThrows(BusinessException.class,()->teams.connect("88"));
            proof.set(challenge.groupName());
            UserContext.set(new LoginUser(2L,"teacher","test"));
            assertThrows(BusinessException.class,()->teams.connect("88"));
            UserContext.set(teacher);
            assertTrue(teams.list(false).teams().get(0).groups().isEmpty());
            assertThrows(BusinessException.class,()->teams.bind(11,"88","7"));
            teams.connect("88");
            assertThrows(BusinessException.class,()->teams.connect("88"));
            assertEquals(2,teams.list(false).teams().get(0).groups().size());
            assertThrows(BusinessException.class,()->teams.bind(13,"88","7"));
            assertThrows(BusinessException.class,()->teams.bind(11,"99","7"));
            assertThrows(BusinessException.class,()->teams.bind(11,"88","5"));
            teams.bind(11,"88","7");
            teams.bind(12,"88","8");
            db.update("INSERT INTO acgo_tracking(class_id,suffix,enabled) SELECT class_id,CONCAT('b',id),1 FROM acgo_class_binding");
            db.update("INSERT INTO acgo_run(class_id,suffix,snapshot_day,state,next_at) SELECT class_id,suffix,'2026-12-15','QUEUED',NOW()-INTERVAL 2 DAY FROM acgo_tracking");
            var calls = new AtomicInteger();
            server.createContext("/collect/88~7,8/", exchange -> {
                calls.incrementAndGet();
                var batch = json.createObjectNode();
                var rows = batch.putArray("batch");
                for (String id : new String[]{"7","8"}) {
                    var row = rows.addObject().put("groupId",id).put("name","class").put("through","2026-12-15");
                    row.putArray("members").addObject().put("id",id).put("personal",0).put("team",0);
                    row.putArray("delta").addObject().put("personalFrom","1970-01-01").put("teamFrom","1970-01-01").put("id",id).put("personal",0).put("team",0).putArray("records");
                }
                var data = json.writeValueAsBytes(batch);
                exchange.sendResponseHeaders(200,data.length);
                try (var out = exchange.getResponseBody()) { out.write(data); }
            });
            ReflectionTestUtils.setField(practice,"port",server.getAddress().getPort());
            ReflectionTestUtils.setField(practice,"token","x".repeat(32));
            ReflectionTestUtils.invokeMethod(practice,"runNext");
            assertEquals(1,calls.get());
            assertEquals(2,db.queryForObject("SELECT COUNT(*) FROM acgo_run WHERE state='SUCCESS'",Integer.class));
            assertEquals("7",db.queryForObject("SELECT members->>'$[0].id' FROM acgo_snapshot WHERE class_id=11",String.class));
            assertEquals("8",db.queryForObject("SELECT members->>'$[0].id' FROM acgo_snapshot WHERE class_id=12",String.class));
            var paperCalls = new AtomicInteger();
            var paperPlan = new java.util.concurrent.atomic.AtomicReference<com.fasterxml.jackson.databind.JsonNode>();
            server.createContext("/papers/88~7", exchange -> {
                paperPlan.set(json.readTree(exchange.getRequestBody()));
                var data = json.createObjectNode();
                if (paperCalls.incrementAndGet() == 1) {
                    data.put("memberCount", 1).putArray("missing");
                    data.putArray("roster").addObject().put("id","123");
                    data.putArray("completed").addObject().put("id","123").put("title","GESP").put("from","1970-01-01");
                    data.putArray("papers").addObject().put("userId","123").put("matchSourceName","GESP")
                            .put("attendNo","9007199254740993123").put("submitTime","2020-12-16 12:00:00").put("score",0);
                } else data.put("error","查询失败");
                var bytes = json.writeValueAsBytes(data);
                exchange.sendResponseHeaders(200,bytes.length);
                try (var out = exchange.getResponseBody()) { out.write(bytes); }
            });
            assertNull(practice.papers(11).snapshot());
            practice.refreshPapers(11, null, "123");
            ((java.util.concurrent.ExecutorService) ReflectionTestUtils.getField(practice,"queue"))
                    .submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("123", paperPlan.get().path("member").asText());
            assertEquals(paperPlan.get().path("today"), paperPlan.get().path("day"));
            assertFalse(paperPlan.get().path("repair").asBoolean());
            assertNull(practice.papers(11).capturedAt());
            assertEquals(1, practice.papers(11).snapshot().path("papers").size());
            paperCalls.set(0);
            for (int i=0; i<2; i++) {
                practice.refreshPapers(11);
                var queue = (java.util.concurrent.ExecutorService) ReflectionTestUtils.getField(practice,"queue");
                queue.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
                assertEquals("9007199254740993123",practice.papers(11).snapshot().at("/papers/0/attendNo").asText());
            }
            assertEquals("查询失败",practice.papers(11).error());
            assertTrue(practice.papers(11).enabled());
            var queue = (java.util.concurrent.ExecutorService) ReflectionTestUtils.getField(practice,"queue");
            var scheduledAt = java.time.LocalDate.now(java.time.ZoneId.of("Asia/Shanghai")).atTime(2, 0);
            db.update("UPDATE acgo_tracking SET enabled=0 WHERE class_id=12");
            db.update("UPDATE acgo_paper_snapshot SET captured_at=?", scheduledAt.minusDays(1));
            practice.schedulePapers(scheduledAt.minusSeconds(1));
            queue.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2, paperCalls.get());
            practice.togglePapers(11, false);
            assertFalse(practice.papers(11).enabled());
            practice.schedulePapers(scheduledAt);
            queue.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2, paperCalls.get());
            practice.togglePapers(11, true);
            paperCalls.set(0);
            practice.schedulePapers(scheduledAt);
            queue.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, paperCalls.get());
            assertNull(practice.papers(11).error());
            db.update("UPDATE acgo_paper_snapshot SET captured_at=?", scheduledAt);
            practice.schedulePapers(scheduledAt.plusHours(1));
            queue.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(1, paperCalls.get());
            db.update("UPDATE acgo_paper_snapshot SET captured_at=?", scheduledAt.minusDays(1));
            practice.schedulePapers(scheduledAt.plusHours(2));
            queue.submit(() -> {}).get(5, java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(2, paperCalls.get());
            UserContext.set(new LoginUser(2L,"teacher","other"));
            assertThrows(BusinessException.class, () -> practice.papers(11));
            assertThrows(BusinessException.class, () -> practice.refreshPapers(11));
            UserContext.set(admin);
            assertEquals(1,practice.papers(11).snapshot().get("memberCount").asInt());
            assertThrows(BusinessException.class, () -> practice.refreshPapers(11));
            assertThrows(BusinessException.class, () -> practice.togglePapers(11,false));
            teams.disconnect(1,"88",true);
            assertThrows(BusinessException.class,()->history.adminScope("88"));
            UserContext.set(teacher);
            assertNull(teams.binding(11).teamId());
            assertFalse(practice.papers(11).bound());
            assertEquals(0,db.queryForObject("SELECT SUM(enabled) FROM acgo_tracking",Integer.class));
        } finally {
            UserContext.clear();
            practice.close();
            server.stop(0);
            source.destroy();
        }
    }
}
