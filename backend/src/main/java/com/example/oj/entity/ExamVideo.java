package com.example.oj.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.fasterxml.jackson.annotation.JsonIgnore;
import lombok.Data;

@Data
public class ExamVideo {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long typeId;
    private Integer examYear;
    private String title;
    @JsonIgnore private String filePath;
    @JsonIgnore private String mimeType;
}
