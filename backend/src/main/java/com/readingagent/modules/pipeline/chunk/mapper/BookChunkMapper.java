package com.readingagent.modules.pipeline.chunk.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.pipeline.chunk.entity.BookChunk;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface BookChunkMapper extends BaseMapper<BookChunk> {
}
