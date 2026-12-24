package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.controller.AcgoSyncController;
import com.example.oj.utils.LoginUser;
import com.example.oj.utils.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import java.time.LocalDate;
import java.util.List;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AcgoSyncServiceTest {
    private final ObjectMapper json = new ObjectMapper();

    @Test
    void onlyAdminControlsTheGlobalQueue() {
        var sync = mock(AcgoSyncService.class);
        var api = new AcgoSyncController(sync);
        try {
            for (String role : List.of("teacher","student")) {
                UserContext.set(new LoginUser(2L,role,"test"));
                assertThrows(BusinessException.class,api::monitor);
                assertThrows(BusinessException.class,()->api.configure(new AcgoSyncController.Controls(true,2500,4000,45)));
            }
            verifyNoInteractions(sync);
        } finally { UserContext.clear(); }
    }

    private ObjectNode group(String day, String answer) {
        var group = json.createObjectNode().put("name","test");
        group.putArray("members").addObject().put("id","7").put("nickname","A");
        var m=group.putArray("delta").addObject().put("id","7").put("personal",1).put("team",1)
                .put("personalFrom",day).put("teamFrom",day);
        m.putArray("records").addObject().put("day",day).put("id",answer).put("time","08:00:00")
                .put("source","个人及作业").put("homeworkTitle","private").put("question","5").put("passed",true);
        return group;
    }

    @Test
    @EnabledIfEnvironmentVariable(named="ACGO_TEST_MYSQL_USER",matches=".+")
    void closedDaysMergeBySourceAndPaperRetriesPreserveEarlierSuccess() throws Exception {
        String port = System.getenv().getOrDefault("ACGO_TEST_MYSQL_PORT","3306");
        var source = new SingleConnectionDataSource("jdbc:mysql://localhost:"+port+"/cppkid_oj",
                System.getenv("ACGO_TEST_MYSQL_USER"),System.getenv("MYSQL_PWD"),true);
        var db = new JdbcTemplate(source);
        try {
            for (String table : List.of("acgo_run","acgo_history_job","acgo_sync_record","acgo_sync_progress","acgo_sync_control","acgo_sync_roster",
                    "acgo_sync_log","acgo_class_binding","acgo_homework_cache","acgo_question")) {
                db.execute("CREATE TEMPORARY TABLE tmp_" + table + " LIKE " + table);
                db.execute("CREATE TEMPORARY TABLE " + table + " LIKE tmp_" + table);
            }
            db.update("INSERT INTO acgo_sync_control(id) VALUES(1)");
            db.update("INSERT INTO acgo_class_binding VALUES (1,1,1,'11','5'),(2,2,2,'22','6')");
            var sync = new AcgoSyncService(db,json);
            var start = LocalDate.of(2025,1,1);
            var plan = sync.plan("11",start,false,false,List.of(1L));
            sync.practice(1,"11",start,group("2025-01-01","20"),plan);
            var next = start.plusDays(1);
            plan = sync.plan("11",next,false,false,List.of(1L));
            assertEquals("7",plan.at("/rosters/5/members/0/id").asText());
            var group = group("2025-01-02","21");
            var archive = sync.practice(1,"11",next,group,plan).archive();
            assertEquals(2,archive.at("/0/records").size());
            assertEquals(1,group.at("/members/0/records").size());
            assertEquals(2,archive.at("/0/team").asInt());
            assertEquals(2,archive.at("/0/personal").asInt());
            var other = sync.plan("22",next,false,false,List.of(2L));
            assertEquals("2025-01-02",other.at("/progress/7/personal").asText());
            assertFalse(other.at("/progress/7").has("team"));
            assertTrue(other.get("rosters").isEmpty());
            var empty = group("2025-01-02","22");
            ((ObjectNode)empty.at("/delta/0")).putNull("personalFrom").putNull("team").putArray("records");
            var result=sync.practice(2,"22",next,empty,other).archive();
            assertEquals(2,result.at("/0/records").size());
            assertFalse(result.toString().contains("private"));
            assertTrue(result.at("/0/team").isNull());
            assertFalse(sync.plan("22",next,false,false,List.of(2L)).at("/progress/7").has("team"));

            var paperPlan=sync.plan("11",next,true,false,List.of(1L));
            var paper=json.createObjectNode().put("memberCount",1);
            paper.putArray("roster").addObject().put("id","7");
            paper.putArray("papers").addObject().put("userId","7").put("attendNo","1000")
                    .put("submitTime","2025-01-02 13:00:00").put("matchSourceName","GESP").put("score",0);
            paper.putArray("completed").addObject().put("id","7").put("title","GESP").put("from","1970-01-01");
            sync.papers(1,paper,paperPlan);
            var retry=sync.plan("22",next,true,false,List.of(2L));
            assertEquals("2025-01-02",retry.at("/progress/7/GESP").asText());
            assertFalse(retry.at("/progress/7").has("CSP-J/S"));
            paper.putArray("papers");
            paper.putArray("completed").addObject().put("id","7").put("title","CSP-J/S").put("from","1970-01-01");
            sync.papers(2,paper,retry);
            assertEquals("1000",paper.at("/papers/0/attendNo").asText());
            assertTrue(sync.monitor().containsKey("classes"));
            sync.roster(2,"group",json.createArrayNode(),LocalDate.now());
            assertTrue(sync.visiblePapers(2,paper).get("papers").isEmpty());
            assertEquals(0,sync.visiblePapers(2,paper).get("memberCount").asInt());
            assertThrows(BusinessException.class,()->sync.configure(true,1,1,1));
            sync.configure(false,2500,4000,45);
            sync.checkFailure(json.createObjectNode().put("code","RATE").put("retrySeconds",7200));
            assertTrue(sync.settings().blocked());
            sync.configure(false,2500,4000,45);
            assertTrue(sync.settings().blocked());
        } finally { source.destroy(); }
    }
}
