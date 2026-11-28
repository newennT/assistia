package com.assistia.service;

import java.util.List;
import java.util.Map;
import java.util.Set;

final class KnowledgeSearchRelevanceMetrics {
    private KnowledgeSearchRelevanceMetrics() {
    }

    static Score evaluate(
            Map<String, Set<String>> relevantDocumentsByQuestion,
            Map<String, List<String>> rankedDocumentsByQuestion,
            int k) {
        if (k < 1 || relevantDocumentsByQuestion.isEmpty()) {
            throw new IllegalArgumentException("Evaluation requires questions and a positive cutoff.");
        }

        double precision = 0.0;
        double recall = 0.0;
        double reciprocalRank = 0.0;
        for (var entry : relevantDocumentsByQuestion.entrySet()) {
            Set<String> relevant = entry.getValue();
            if (relevant == null || relevant.isEmpty()) {
                throw new IllegalArgumentException("Every question must have relevance judgments.");
            }
            List<String> ranked = rankedDocumentsByQuestion.getOrDefault(entry.getKey(), List.of());
            List<String> topK = ranked.stream().limit(k).toList();
            long relevantHits = topK.stream().filter(relevant::contains).distinct().count();
            precision += (double) relevantHits / k;
            recall += (double) relevantHits / relevant.size();
            for (int rank = 0; rank < topK.size(); rank++) {
                if (relevant.contains(topK.get(rank))) {
                    reciprocalRank += 1.0 / (rank + 1);
                    break;
                }
            }
        }

        int questions = relevantDocumentsByQuestion.size();
        return new Score(precision / questions, recall / questions, reciprocalRank / questions);
    }

    record Score(double precisionAtK, double recallAtK, double meanReciprocalRank) {
    }
}
