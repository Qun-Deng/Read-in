package com.readingagent.modules.plan.service;

import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.model.dto.UpdatePlanItemRequest;
import com.readingagent.modules.plan.model.vo.PlanItemVO;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import org.springframework.stereotype.Service;

@Service
public class PlanItemService {
    private final ReadingPlanStore store;

    public PlanItemService(ReadingPlanStore store) {
        this.store = store;
    }

    public PlanItemVO updateStatus(long itemId, UpdatePlanItemRequest request) {
        ReadingPlanItem item = store.updateActiveItemStatus(itemId, request.status());
        return PlanItemVO.from(item);
    }
}
