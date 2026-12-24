package com.example.oj.controller;

import com.example.oj.common.BusinessException;
import com.example.oj.entity.User;
import com.example.oj.entity.ClassGroup;
import com.example.oj.mapper.ClassGroupMapper;
import com.example.oj.mapper.ClassMemberMapper;
import com.example.oj.mapper.LessonMapper;
import com.example.oj.mapper.LessonStudentTierMapper;
import com.example.oj.mapper.PetGrantMapper;
import com.example.oj.mapper.UserMapper;
import com.example.oj.mapper.UserSessionMapper;
import com.example.oj.utils.LoginUser;
import com.example.oj.utils.UserContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import com.example.oj.controller.TeacherStudentController.BatchRequest;
import com.example.oj.controller.TeacherStudentController.BatchStudent;
import com.example.oj.utils.PasswordUtils;
import org.mockito.ArgumentCaptor;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.ArgumentMatchers.any;

import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TeacherStudentControllerTest {
    private final UserMapper users = mock(UserMapper.class);
    private final UserSessionMapper sessions = mock(UserSessionMapper.class);
    private final ClassGroupMapper classes = mock(ClassGroupMapper.class);
    private final ClassMemberMapper members = mock(ClassMemberMapper.class);
    private final LessonMapper lessons = mock(LessonMapper.class);
    private final LessonStudentTierMapper lessonTiers = mock(LessonStudentTierMapper.class);
    private final PetGrantMapper petGrants = mock(PetGrantMapper.class);
    private final TeacherStudentController controller = new TeacherStudentController(users, sessions, classes, members, lessons, lessonTiers, petGrants);

    @AfterEach
    void cleanup() { UserContext.clear(); }

    @Test
    void classTiersAllowAdminReadOnlyAndRejectOtherTeachers() {
        when(classes.selectById(1L)).thenReturn(ClassGroup.builder().teacherId(11L).build());
        UserContext.set(new LoginUser(10L, "teacher", "other"));
        assertThrows(BusinessException.class, () -> controller.tiers(1L));
        UserContext.set(new LoginUser(12L, "student", "student"));
        assertThrows(BusinessException.class, () -> controller.tiers(1L));
        UserContext.set(new LoginUser(99L, "SUPER_ADMIN", "admin"));
        controller.tiers(1L);
        assertThrows(BusinessException.class, () -> controller.setTier(1L, 2L, 3L, new TeacherStudentController.TierRequest()));
    }

    @Test
    void batchCreatesOnlyOwnedStudentsAndPreservesLeadingZeros() {
        UserContext.set(new LoginUser(7L, "teacher", "t"));
        var batch = new BatchRequest(List.of(new BatchStudent("abc", "00123456", "小明", ""),
                new BatchStudent("xyz", "87654321", "", "")));
        controller.createBatch(batch);
        var saved = ArgumentCaptor.forClass(User.class);
        verify(users, times(2)).insert(saved.capture());
        for (int i = 0; i < 2; i++) {
            var user = saved.getAllValues().get(i);
            assertEquals("student", user.getRole());
            assertEquals(7L, user.getCreatedBy());
            assertEquals(batch.students().get(i).username(), user.getUsername());
            assertTrue(PasswordUtils.matches(batch.students().get(i).password(), user.getPasswordHash()));
        }
        verifyNoInteractions(members);
    }

    @Test
    void batchRejectsUnauthorizedRolesAndDuplicateNamesBeforeWriting() {
        var row = new BatchStudent("abc", "01234567", "", "");
        for (String role : List.of("student", "SUPER_ADMIN")) {
            UserContext.set(new LoginUser(7L, role, "test"));
            assertThrows(BusinessException.class, () -> controller.createBatch(new BatchRequest(List.of(row))));
        }
        UserContext.set(new LoginUser(7L, "teacher", "test"));
        assertThrows(BusinessException.class, () -> controller.createBatch(new BatchRequest(List.of(row, row))));
        verifyNoInteractions(users);
        when(users.selectList(any())).thenReturn(List.of(User.builder().username("abc").build()));
        assertThrows(BusinessException.class, () -> controller.createBatch(new BatchRequest(List.of(row))));
        verify(users, times(0)).insert(any(User.class));
    }

    @Test
    void batchRequiresEightAsciiDigits() {
        try (var factory = jakarta.validation.Validation.buildDefaultValidatorFactory()) {
            for (String password : List.of("1234567", "123456789", "12345abc", "１２３４５６７８", "00000001")) {
                var batch = new BatchRequest(List.of(new BatchStudent("abc", password, "", "")));
                assertEquals(password.equals("00000001"), factory.getValidator().validate(batch).isEmpty());
            }
        }
    }

    @Test
    void teacherCannotResetAnotherTeachersStudentPassword() {
        UserContext.set(LoginUser.builder().userId(10L).role("teacher").build());
        User student = User.builder().id(30L).role("student").createdBy(11L).build();
        when(users.selectById(30L)).thenReturn(student);
        TeacherStudentController.PasswordRequest request = new TeacherStudentController.PasswordRequest();
        request.password = "newpassword";

        assertThrows(BusinessException.class, () -> controller.resetPassword(30L, request));
        verifyNoInteractions(sessions, classes, members, lessons, lessonTiers);
    }
}
