package com.readingagent.modules.assistant.tool;

import com.readingagent.modules.agent.tool.ReadOnlyAgentTool;
import com.readingagent.modules.assistant.model.ToolResult;
import com.readingagent.modules.home.HomeService;
import com.readingagent.modules.home.HomeVO;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.model.vo.ReadingPlanVO;
import com.readingagent.modules.plan.service.PlanProposalService;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Component;

/** Facts about the reader's shelf, rhythm and plan, stated plainly for the answer model (not cited). */
@Component
public class ReadingOverviewTool implements ReadOnlyAgentTool<ZoneId, ToolResult> {
    private final HomeService homeService;
    private final PlanProposalService plans;

    public ReadingOverviewTool(HomeService homeService, PlanProposalService plans) {
        this.homeService = homeService;
        this.plans = plans;
    }

    @Override
    public ToolResult execute(ZoneId zone) {
        HomeVO home = homeService.home(zone);
        List<String> facts = new ArrayList<>();
        facts.add("今天是 %s。".formatted(LocalDate.now(zone)));
        facts.add("书架共 %d 本书，%d 条划线批注，%d 篇读后札记，图谱中 %d 个概念、%d 处关联。".formatted(
                home.counts().books(), home.counts().notes(), home.counts().reflections(),
                home.counts().concepts(), home.counts().links()));
        for (HomeVO.ContinueBook book : home.continueReading()) {
            facts.add(book.progressPercent() == null
                    ? "未开始：《%s》。".formatted(book.title())
                    : "在读：《%s》，进度 %s%%。".formatted(book.title(), book.progressPercent().stripTrailingZeros().toPlainString()));
        }
        var rhythm = home.rhythm();
        facts.add("今天读了 %d 分钟；近 7 天共 %d 分钟，其中 %d 天有阅读；连续阅读 %d 天。".formatted(
                rhythm.todaySeconds() / 60, rhythm.weekSeconds() / 60, rhythm.activeDaysThisWeek(), rhythm.streakDays()));
        ReadingPlanVO plan = plans.active();
        if (plan == null) {
            facts.add("目前没有进行中的阅读计划。");
        } else {
            long done = plan.items().stream()
                    .filter(item -> item.status() == ReadingPlanItem.Status.COMPLETED)
                    .count();
            facts.add("进行中的阅读计划：%s 至 %s，每天 %d 分钟，已完成 %d/%d 项。".formatted(
                    plan.startDate(), plan.endDate(), plan.dailyMinutes(), done, plan.items().size()));
            LocalDate today = LocalDate.now(zone);
            plan.items().stream()
                    .filter(item -> today.equals(item.scheduledDate()))
                    .forEach(item -> facts.add("今日计划：《%s》约 %d 分钟（%s）。".formatted(
                            item.bookTitle(), item.plannedMinutes(), item.status().name())));
        }
        return new ToolResult(List.of(), facts);
    }
}
