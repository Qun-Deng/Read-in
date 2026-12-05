package com.readingagent.modules.pipeline.job.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.pipeline.job.entity.ParseJob;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ParseJobMapper extends BaseMapper<ParseJob> {
}
