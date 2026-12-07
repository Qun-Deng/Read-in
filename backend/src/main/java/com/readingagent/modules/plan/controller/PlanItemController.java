package com.readingagent.modules.plan.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.plan.model.dto.UpdatePlanItemRequest;
import com.readingagent.modules.plan.model.vo.PlanItemVO;
import com.readingagent.modules.plan.service.PlanItemService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/plan-items")
public class PlanItemController {
    private final PlanItemService planItems;

    public PlanItemController(PlanItemService planItems) {
        this.planItems = planItems;
    }

    @PatchMapping("/{itemId}")
    public Result<PlanItemVO> update(
            @PathVariable Long itemId,
            @Valid @RequestBody UpdatePlanItemRequest request) {
        return Result.success(planItems.updateStatus(itemId, request));
    }
}
