package com.example.oj.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.example.oj.entity.ClassGroup;

import com.example.oj.vo.ClassVO;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface ClassGroupMapper extends BaseMapper<ClassGroup> {
    @Select("""
            SELECT c.id, c.teacher_id AS teacherId, u.username AS teacherUsername,
                   COALESCE(NULLIF(u.real_name,''), u.nickname) AS teacherName,
                   c.class_type_id AS classTypeId, t.name AS classTypeName, c.class_name AS className,
                   c.description, c.status, c.created_at AS createdAt,
                   (SELECT COUNT(*) FROM class_member m WHERE m.class_id=c.id) AS studentCount
            FROM class_group c
            LEFT JOIN `user` u ON u.id=c.teacher_id
            LEFT JOIN class_type t ON t.id=c.class_type_id
            ORDER BY c.id DESC
            """)
    List<ClassVO> listForAdmin();
}
