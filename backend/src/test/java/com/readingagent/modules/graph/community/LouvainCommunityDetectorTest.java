package com.readingagent.modules.graph.community;

import static org.assertj.core.api.Assertions.assertThat;

import com.readingagent.modules.graph.community.LouvainCommunityDetector.DetectionResult;
import com.readingagent.modules.graph.community.LouvainCommunityDetector.WeightedEdge;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;

class LouvainCommunityDetectorTest {

    @Test
    void separatesTwoDenseCliquesConnectedByAWeakBridge() {
        List<Long> nodes = List.of(1L, 2L, 3L, 4L, 5L, 6L);
        List<WeightedEdge> edges = List.of(
                // Dense cluster A: {1, 2, 3}
                new WeightedEdge(1L, 2L, 3.0),
                new WeightedEdge(2L, 3L, 3.0),
                new WeightedEdge(1L, 3L, 2.5),
                // Dense cluster B: {4, 5, 6}
                new WeightedEdge(4L, 5L, 3.0),
                new WeightedEdge(5L, 6L, 3.0),
                new WeightedEdge(4L, 6L, 2.5),
                // Weak bridge between clusters
                new WeightedEdge(3L, 4L, 0.2));

        LouvainCommunityDetector detector = new LouvainCommunityDetector(1.0);
        DetectionResult result = detector.detect(nodes, edges);

        assertThat(result.communities()).hasSize(2);
        assertThat(result.modularity()).isGreaterThan(0.35);
        List<Set<Long>> sets = result.communities().stream()
                .map(c -> Set.copyOf(c.memberIds()))
                .toList();
        assertThat(sets).containsExactlyInAnyOrder(Set.of(1L, 2L, 3L), Set.of(4L, 5L, 6L));

        // Deterministic on repeat runs.
        DetectionResult second = detector.detect(nodes, edges);
        assertThat(second).isEqualTo(result);
    }

    @Test
    void handlesEmptyAndDisconnectedGraphsGracefully() {
        LouvainCommunityDetector detector = new LouvainCommunityDetector();

        DetectionResult empty = detector.detect(List.of(), List.of());
        assertThat(empty.communities()).isEmpty();
        assertThat(empty.modularity()).isZero();

        DetectionResult singletons = detector.detect(List.of(10L, 20L), List.of());
        assertThat(singletons.communities()).hasSize(2);
        assertThat(singletons.modularity()).isZero();
    }
}
