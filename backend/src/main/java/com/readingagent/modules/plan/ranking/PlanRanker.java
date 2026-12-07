package com.readingagent.modules.plan.ranking;

import com.readingagent.modules.plan.model.PlanRankerInput;
import com.readingagent.modules.plan.model.PlanRankingResponse;

public interface PlanRanker {

    PlanRankingResponse rank(PlanRankerInput input);
}
