package com.readingagent.modules.profile.evidence.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.profile.evidence.mapper.ProfileEvidenceMapper;
import com.readingagent.modules.profile.evidence.model.ProfileEvidenceQuery;
import com.readingagent.modules.profile.evidence.model.ReadingBehaviorSummary;
import org.springframework.stereotype.Component;

@Component
public class ProfileReadingEvidenceTool
        implements ReadOnlyAgentTool<ProfileEvidenceQuery, ReadingBehaviorSummary> {
    private final ProfileEvidenceMapper mapper;

    public ProfileReadingEvidenceTool(ProfileEvidenceMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public ReadingBehaviorSummary execute(ProfileEvidenceQuery input) {
        Long userId = currentUserId();
        var totals = mapper.readingTotals(userId);
        var preferredHour = mapper.preferredHour(userId);
        long totalSessions = totals == null || totals.totalSessions() == null
                ? 0 : totals.totalSessions();
        int activeDays = totals == null || totals.activeDays() == null
                ? 0 : totals.activeDays();
        long averageSeconds = totals == null || totals.averageSessionSeconds() == null
                ? 0 : Math.round(totals.averageSessionSeconds());
        return new ReadingBehaviorSummary(
                totalSessions,
                activeDays,
                averageSeconds,
                preferredHour == null ? null : preferredHour.hour(),
                mapper.recentStrongSessions(userId, input.sessionLimit()));
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }
}
