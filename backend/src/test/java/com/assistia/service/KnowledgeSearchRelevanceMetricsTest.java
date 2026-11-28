package com.assistia.service;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeSearchRelevanceMetricsTest {
    @Test
    void calculatesPrecisionRecallAndMeanReciprocalRankAtK() {
        Map<String, Set<String>> judgments = Map.of(
                "first", Set.of("a", "b"),
                "second", Set.of("c"));
        Map<String, List<String>> rankings = Map.of(
                "first", List.of("a", "x", "b"),
                "second", List.of("x", "c", "y"));

        var score = KnowledgeSearchRelevanceMetrics.evaluate(judgments, rankings, 3);

        assertThat(score.precisionAtK()).isEqualTo(0.5);
        assertThat(score.recallAtK()).isEqualTo(1.0);
        assertThat(score.meanReciprocalRank()).isEqualTo(0.75);
    }

    @Test
    void treatsUnfilledRanksAsNotRelevantAndRequiresJudgments() {
        var score = KnowledgeSearchRelevanceMetrics.evaluate(
                Map.of("question", Set.of("expected")),
                Map.of("question", List.of("other")),
                3);

        assertThat(score.precisionAtK()).isZero();
        assertThat(score.recallAtK()).isZero();
        assertThat(score.meanReciprocalRank()).isZero();
        assertThatThrownBy(() -> KnowledgeSearchRelevanceMetrics.evaluate(Map.of(), Map.of(), 3))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> KnowledgeSearchRelevanceMetrics.evaluate(
                Map.of("question", Set.of()), Map.of(), 3))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
