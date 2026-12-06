package com.readingagent.modules.profile.model.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("profile_facets")
public class ProfileFacet {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String facetType;
    private String facetValue;
    private String normalizedValue;
    private String stance;
    private String origin;
    private BigDecimal confidence;
    private String statement;
    private String status;
    private OffsetDateTime lastObservedAt;
    private OffsetDateTime createdAt;
    private OffsetDateTime updatedAt;
}
