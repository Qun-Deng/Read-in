package com.readingagent.modules.plan.replan;

import com.readingagent.modules.plan.model.ReplanExplainerInput;

public interface ReplanExplainer {

    String explain(ReplanExplainerInput input);
}
