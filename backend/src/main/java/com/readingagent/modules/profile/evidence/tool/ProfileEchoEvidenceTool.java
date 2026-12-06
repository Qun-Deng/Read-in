package com.readingagent.modules.profile.evidence.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.profile.evidence.mapper.ProfileEvidenceMapper;
import com.readingagent.modules.profile.evidence.model.ProfileEchoEvidence;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceQuery;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class ProfileEchoEvidenceTool
        implements ReadOnlyAgentTool<ProfileEvidenceQuery, List<ProfileEchoEvidence>> {
    private final ProfileEvidenceMapper mapper;

    public ProfileEchoEvidenceTool(ProfileEvidenceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public List<ProfileEchoEvidence> execute(ProfileEvidenceQuery input) {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return mapper.savedEchoes(userId, input.echoLimit()).stream()
                .map(echo -> new ProfileEchoEvidence(
                        echo.echoId(),
                        echo.relationType(),
                        truncate(echo.explanation(), 500),
                        truncate(echo.sourceBookTitle(), 120),
                        truncate(echo.candidateBookTitle(), 120)))
                .toList();
    }

    private String truncate(String value, int max) {
        if (value == null || value.length() <= max) {
            return value;
        }
        return value.substring(0, max);
    }
}
