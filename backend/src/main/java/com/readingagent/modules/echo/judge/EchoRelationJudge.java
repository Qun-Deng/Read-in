package com.readingagent.modules.echo.judge;

import com.readingagent.modules.echo.model.EchoCandidate;
import com.readingagent.modules.echo.model.EchoJudgement;
import com.readingagent.modules.echo.model.SourceNoteEvidence;
import java.util.List;

public interface EchoRelationJudge {

    List<EchoJudgement> judge(
            SourceNoteEvidence source,
            List<EchoCandidate> candidates,
            int maxSuggestions);
}
