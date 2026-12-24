package com.example.oj.service;

import com.example.oj.common.BusinessException;
import com.example.oj.controller.AcgoHistoryController;
import java.time.LocalDate;
import com.example.oj.entity.ClassGroup;
import com.example.oj.mapper.ClassGroupMapper;
import com.example.oj.utils.LoginUser;
import com.example.oj.utils.UserContext;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class AcgoPracticeServiceTest {
    private final ClassGroupMapper classes = mock(ClassGroupMapper.class);
    private final JdbcTemplate db = mock(JdbcTemplate.class);
    private final AcgoPracticeService service = new AcgoPracticeService(classes, db, new ObjectMapper(), mock(AcgoHistoryService.class), mock(AcgoSyncService.class));

    private void teacherWithClass(long teacherId, String name) {
        UserContext.set(new LoginUser(teacherId, "teacher", "test"));
        when(classes.selectById(1L)).thenReturn(ClassGroup.builder()
                .id(1L).teacherId(7L).className(name).status(1).build());
    }

    @AfterEach
    void cleanup() {
        UserContext.clear();
        service.close();
    }

    @Test
    void adminCanReadClassButCannotStartCollection() {
        teacherWithClass(7L, "A");
        UserContext.set(new LoginUser(99L, "SUPER_ADMIN", "admin"));
        assertFalse(service.report(1L, null).enabled());
        assertThrows(BusinessException.class, () -> service.toggle(1L, true));
        assertThrows(BusinessException.class, () -> service.refresh(1L, LocalDate.now().minusDays(1)));
        var history = mock(AcgoHistoryService.class);
        var api = new AcgoHistoryController(service, history);
        assertThrows(BusinessException.class, () -> api.submit(1L, null, new AcgoHistoryController.Request("all")));
        verifyNoInteractions(history);
    }

    @Test
    void allTimeIncludesToday() {
        var today = LocalDate.of(2026,12,16);
        assertEquals(new AcgoHistoryService.Period(LocalDate.of(1970,1,1), today), AcgoHistoryService.allTime(today));
    }

    @Test
    void teacherCannotQueueWholeTeamOtherClassOrDisabledClass() {
        var history = mock(AcgoHistoryService.class);
        var api = new AcgoHistoryController(service, history);
        var all = new AcgoHistoryController.Request("all");
        teacherWithClass(7L, "周六班 0066");
        assertThrows(BusinessException.class, () -> api.submit(null, "123", all));
        assertThrows(BusinessException.class, () -> api.submit(1L, null, all));
        assertThrows(BusinessException.class, () -> api.details(2L, null, "123"));
        verifyNoInteractions(history);
    }

    @Test
    void suffixAloneDoesNotAuthorizeAccess() {
        teacherWithClass(7L, "周六班 0066");
        assertNull(service.report(1L, null).suffix());
        assertThrows(BusinessException.class, () -> service.toggle(1L, true));
    }

    @Test
    void onlyCanonicalAcgoLinksCanSelectTeams() {
        assertEquals("9007199254740993123", AcgoTeamService.teamId("https://www.acgo.cn/team/9007199254740993123/members?x=y"));
        for (String link : new String[]{"https://acgo.cn.example.com/team/1","http://localhost/team/1","https://acgo.cn/team/1/../2"}) {
            assertThrows(BusinessException.class, () -> AcgoTeamService.teamId(link));
        }
    }

    @Test
    void retryOnlyTransientAndPartialFailuresTwice() {
        var now = java.time.LocalDateTime.of(2026, 12, 16, 0, 0);
        assertEquals(now.plusMinutes(15), AcgoPracticeService.retryAt("FAILED", 1, now));
        assertEquals(now.plusMinutes(60), AcgoPracticeService.retryAt("PARTIAL", 2, now));
        assertNull(AcgoPracticeService.retryAt("FAILED", 3, now));
        for (String state : new String[]{"LOGIN", "CONFIG", "SUCCESS"}) {
            assertNull(AcgoPracticeService.retryAt(state, 1, now));
        }
    }

    @Test
    void anotherTeacherCannotReadOrEnable() {
        teacherWithClass(9L, "周六班 0066");
        assertThrows(BusinessException.class, () -> service.report(1L, null));
        assertThrows(BusinessException.class, () -> service.toggle(1L, true));
        verifyNoInteractions(db);
    }

    @Test
    void unboundClassCannotStart() {
        teacherWithClass(7L, "周六班 066");
        assertThrows(BusinessException.class, () -> service.toggle(1L, true));
    }
}
