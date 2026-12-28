package com.eval.gameeval.models.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;
import lombok.experimental.Accessors;

@Data
@Accessors(chain = true)
@TableName("classroom")
public class Classroom {
    private Long id;
    private Long ownerId;
    private String name;
}
