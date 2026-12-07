package com.readingagent.modules.graph.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.graph.query.GraphQueryService;
import com.readingagent.modules.graph.query.GraphVO;
import com.readingagent.modules.graph.query.RelatedLinkVO;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GraphController {
    private final GraphQueryService graphQueryService;

    public GraphController(GraphQueryService graphQueryService) {
        this.graphQueryService = graphQueryService;
    }

    @GetMapping("/api/graph")
    public Result<GraphVO> graph(
            @RequestParam(required = false) Long bookId,
            @RequestParam(required = false) Integer concepts) {
        return Result.success(graphQueryService.graph(bookId, concepts));
    }

    @GetMapping("/api/notes/{noteId}/links")
    public Result<List<RelatedLinkVO>> linksOfNote(@PathVariable Long noteId) {
        return Result.success(graphQueryService.linksOfNote(noteId));
    }

    @DeleteMapping("/api/graph/links/{linkId}")
    public Result<Void> removeLink(@PathVariable Long linkId) {
        graphQueryService.removeLink(linkId);
        return Result.success();
    }
}
