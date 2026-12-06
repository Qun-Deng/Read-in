package com.readingagent.modules.echo.service;

import com.readingagent.modules.echo.model.vo.CrossBookEchoVO;
import com.readingagent.modules.echo.model.EchoStatus;
import java.util.List;

public interface CrossBookEchoService {

    List<CrossBookEchoVO> evaluateForNote(Long sourceNoteId);

    List<CrossBookEchoVO> list(Long bookId, EchoStatus status);

    CrossBookEchoVO get(Long echoId);

    CrossBookEchoVO save(Long echoId);

    CrossBookEchoVO ignore(Long echoId);
}
