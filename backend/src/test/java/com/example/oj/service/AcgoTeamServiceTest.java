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

class AcgoTeamServiceTest {
    @Test
    @EnabledIfEnvironmentVariable(named="ACGO_TEST_MYSQL_USER", matches=".+")
    void grantsAndBatchAreIsolatedByTeamAndBinding() throws Exception {
        var source = new SingleConnectionDataSource("jdbc:mysql://localhost:3306/cppkid_oj",
                System.getenv("ACGO_TEST_MYSQL_USER"), System.getenv("MYSQL_PWD"), true);
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        var db = new JdbcTemplate(source);
        var json = new ObjectMapper();
        var teams = new AcgoTeamService(db,json);
        var history = new AcgoHistoryService(db,json);
        var practice = new AcgoPracticeService(mock(ClassGroupMapper.class),db,json,history);
        try {
            for (String table : new String[]{"user","class_group","acgo_team","acgo_teacher_team","acgo_class_binding",
                    "acgo_week_start","acgo_tracking","acgo_history_job","acgo_pass_member","acgo_snapshot","acgo_run","acgo_question"}) {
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
                    var row = rows.addObject().put("groupId",id).put("name","class").put("through","2026-12-16");
                    row.putArray("members").addObject().put("id",id).put("personal",0).put("team",0);
                    row.putArray("archive").addObject().put("id",id).put("personal",0).put("team",0).putArray("records");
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
            UserContext.set(admin);
            teams.disconnect(1,"88",true);
            assertThrows(BusinessException.class,()->history.adminScope("88"));
            UserContext.set(teacher);
            assertNull(teams.binding(11).teamId());
            assertEquals(0,db.queryForObject("SELECT SUM(enabled) FROM acgo_tracking",Integer.class));
        } finally {
            UserContext.clear();
            practice.close();
            server.stop(0);
            source.destroy();
        }
    }
}
