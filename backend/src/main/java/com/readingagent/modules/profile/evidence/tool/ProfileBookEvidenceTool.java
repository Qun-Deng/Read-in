package com.readingagent.modules.profile.evidence.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.profile.evidence.mapper.ProfileEvidenceMapper;
import com.readingagent.modules.profile.evidence.model.BookEngagementEvidence;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceQuery;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ProfileBookEvidenceTool
        implements ReadOnlyAgentTool<ProfileEvidenceQuery, List<BookEngagementEvidence>> {
    private final ProfileEvidenceMapper mapper;

    public ProfileBookEvidenceTool(ProfileEvidenceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<BookEngagementEvidence> execute(ProfileEvidenceQuery input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return mapper.books(userId, input.bookLimit());
    }
}
