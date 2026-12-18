package com.readingagent.modules.graph.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AiRateLimiter;
import com.readingagent.modules.graph.community.GraphCommunityService;
import com.readingagent.modules.graph.query.GraphCommunityVO;
import com.readingagent.modules.graph.query.GraphQueryService;
import com.readingagent.modules.graph.query.GraphVO;
import com.readingagent.modules.graph.query.RelatedLinkVO;
import java.util.List;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class GraphController {
    private final GraphQueryService graphQueryService;
    private final GraphCommunityService graphCommunityService;
    private final AiRateLimiter rateLimiter;

    public GraphController(
            GraphQueryService graphQueryService,
            GraphCommunityService graphCommunityService,
            AiRateLimiter rateLimiter) {
        this.graphQueryService = graphQueryService;
        this.graphCommunityService = graphCommunityService;
        this.rateLimiter = rateLimiter;
    }

    @GetMapping("/api/graph")
    public Result<GraphVO> graph(
            @RequestParam(required = false) Long bookId,
            @RequestParam(required = false) Integer concepts) {
        return Result.success(graphQueryService.graph(bookId, concepts));
    }

    @GetMapping("/api/graph/communities")
    public Result<List<GraphCommunityVO>> communities() {
        return Result.success(graphCommunityService.listCurrentUser());
    }

    @PostMapping("/api/graph/communities/rebuild")
    public Result<List<GraphCommunityVO>> rebuildCommunities() {
        rateLimiter.checkCurrentUserRequest();
        return Result.success(graphCommunityService.rebuildCurrentUser());
    }

    @GetMapping("/api/notes/{noteId}/links")
    public Result<List<RelatedLinkVO>> linksOfNote(@PathVariable Long noteId) {
        return Result.success(graphQueryService.linksOfNote(noteId));
    }

    @GetMapping("/api/graph/links")
    public Result<List<GraphQueryService.LinkRow>> between(@RequestParam long first, @RequestParam long second) {
        return Result.success(graphQueryService.between(first, second));
    }

    @DeleteMapping("/api/graph/links/{linkId}")
    public Result<Void> removeLink(@PathVariable Long linkId) {
        graphQueryService.removeLink(linkId);
        return Result.success();
    }
}
