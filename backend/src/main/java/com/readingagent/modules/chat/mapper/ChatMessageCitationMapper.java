package com.readingagent.modules.chat.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.readingagent.modules.chat.model.entity.ChatMessageCitation;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ChatMessageCitationMapper extends BaseMapper<ChatMessageCitation> {
}
