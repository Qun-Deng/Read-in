package com.readingagent.modules.plan.tool;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.plan.persistence.PlanToolMapper;
import java.math.BigDecimal;
import java.util.List;
import org.springframework.stereotype.Component;

@Component
public class PlanProfileTool implements ReadOnlyAgentTool<PlanProfileTool.Query, PlanProfileTool.Snapshot> {
    private static final int MAX_FACETS = 20;
    private static final int MAX_STATEMENT_LENGTH = 500;

    private final PlanToolMapper mapper;

    public PlanProfileTool(PlanToolMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Snapshot execute(Query input) {
        Long userId = currentUserId();
        long version = valueOrZero(mapper.profileVersion(userId));
        long total = mapper.activeProfileFacetCount(userId);
        List<PlanToolMapper.ProfileFacetRow> rows = mapper.activeProfileFacets(
                userId, input.facetLimit() + 1);

        List<Facet> facets = rows.stream()
                .limit(input.facetLimit())
                .map(this::facet)
                .toList();
        int omitted = (int) Math.min(Integer.MAX_VALUE, Math.max(0, total - facets.size()));
        return new Snapshot(version, facets, omitted, omitted > 0);
    }

    private Facet facet(PlanToolMapper.ProfileFacetRow row) {
        String statement = row.statement();
        boolean statementTruncated = statement != null && statement.length() > MAX_STATEMENT_LENGTH;
        if (statementTruncated) {
            statement = statement.substring(0, MAX_STATEMENT_LENGTH);
        }
        return new Facet(
                row.id(),
                row.type(),
                row.value(),
                row.stance(),
                row.origin(),
                row.confidence(),
                statement,
                statementTruncated);
    }

    private long valueOrZero(Long value) {
        return value == null ? 0 : value;
    }

    private Long currentUserId() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return userId;
    }

    public record Query(int facetLimit) {
        public Query {
            if (facetLimit < 1 || facetLimit > MAX_FACETS) {
                throw new IllegalArgumentException("facetLimit must be between 1 and 20");
            }
        }
    }

    public record Snapshot(
            long profileVersion,
            List<Facet> facets,
            int omittedFacetCount,
            boolean truncated) {
        public Snapshot {
            facets = List.copyOf(facets);
        }
    }

    public record Facet(
            long id,
            String type,
            String value,
            String stance,
            String origin,
            BigDecimal confidence,
            String statement,
            boolean statementTruncated) {
    }
}
