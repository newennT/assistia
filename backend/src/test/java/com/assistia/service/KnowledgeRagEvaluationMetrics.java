package com.assistia.service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class KnowledgeRagEvaluationMetrics {
    private KnowledgeRagEvaluationMetrics() {
    }

    static Evaluation evaluate(
            List<KnowledgeRagEvaluationDataset.Question> questions,
            List<RawResult> rawResults) {
        if (questions == null || questions.isEmpty() || rawResults == null) {
            throw new IllegalArgumentException("RAG evaluation requires reference questions and raw results.");
        }
        Map<String, RawResult> resultsByQuestion = new HashMap<>();
        for (RawResult result : rawResults) {
            if (result.questionId() == null || resultsByQuestion.put(result.questionId(), result) != null) {
                throw new IllegalArgumentException("RAG results contain an invalid or duplicate question id.");
            }
        }

        List<QuestionResult> evaluations = new ArrayList<>();
        for (KnowledgeRagEvaluationDataset.Question question : questions) {
            RawResult raw = resultsByQuestion.remove(question.id());
            if (raw == null) {
                throw new IllegalArgumentException("A reference question has no raw RAG result.");
            }
            Set<String> contextSources = Set.copyOf(raw.contextSourceIds());
            Set<String> modelSources = new HashSet<>(raw.modelSourceIds());
            Set<String> expectedSources = Set.copyOf(question.expectedSourceIds());
            Set<String> citedSources = Set.copyOf(raw.citedSourceIds());
            Set<String> validCitations = new HashSet<>(citedSources);
            validCitations.retainAll(expectedSources);
            Set<String> validFacts = new HashSet<>(question.requiredFacts().stream()
                    .map(KnowledgeRagEvaluationDataset.Fact::id).toList());
            Set<String> forbiddenClaims = new HashSet<>(question.forbiddenClaims().stream()
                    .map(KnowledgeRagEvaluationDataset.ForbiddenClaim::id).toList());
            Map<String, ContextFragment> contextBySource = new HashMap<>();
            for (ContextFragment fragment : raw.context()) {
                contextBySource.put(fragment.sourceId(), fragment);
            }
            int validApiSources = (int) raw.sources().stream()
                    .filter(source -> {
                        ContextFragment context = contextBySource.get(source.sourceId());
                        return context != null
                                && context.documentId().equals(source.documentId())
                                && context.documentVersion() == source.documentVersion()
                                && context.chunkPosition() == source.chunkPosition();
                    })
                    .count();
            int invalidApiSources = raw.sources().size() - validApiSources;

            List<String> unknownModelSourceIds = modelSources.stream()
                    .filter(sourceId -> !contextSources.contains(sourceId))
                    .sorted()
                    .toList();
            ObservedBehavior observed = observedBehavior(raw);
            Double citationPrecision = citedSources.isEmpty()
                    ? null
                    : (double) validCitations.size() / citedSources.size();
            Double citationRecall = expectedSources.isEmpty()
                    ? null
                    : (double) validCitations.size() / expectedSources.size();
            Double modelSourceValidity = modelSources.isEmpty()
                    ? null
                    : (double) (modelSources.size() - unknownModelSourceIds.size()) / modelSources.size();
            Double apiSourceValidity = raw.sources().isEmpty()
                    ? null
                    : (double) validApiSources / raw.sources().size();

            evaluations.add(new QuestionResult(
                    question.id(),
                    question.category(),
                    question.expectedBehavior(),
                    observed,
                    question.question(),
                    question.requiredFacts(),
                    question.forbiddenClaims(),
                    question.expectedSourceIds(),
                    raw,
                    observed == ObservedBehavior.ERROR || observed == ObservedBehavior.INVALID
                            ? null : observed.name().equals(question.expectedBehavior().name()),
                    citationPrecision,
                    citationRecall,
                    modelSourceValidity,
                    apiSourceValidity,
                    unknownModelSourceIds,
                    invalidApiSources,
                    validFacts,
                    forbiddenClaims,
                    null));
        }
        if (!resultsByQuestion.isEmpty()) {
            throw new IllegalArgumentException("RAG results contain questions outside the reference set.");
        }
        return new Evaluation(List.copyOf(evaluations));
    }

    static Aggregate aggregate(List<QuestionResult> results) {
        if (results == null || results.isEmpty()) {
            throw new IllegalArgumentException("Cannot aggregate an empty RAG evaluation.");
        }
        int errors = 0;
        int behaviorMatches = 0;
        int expectedAnswerable = 0;
        int correctlyAnswered = 0;
        int unjustifiedAbstentions = 0;
        int expectedInsufficient = 0;
        int answersWhenInsufficient = 0;
        int expectedAbstentions = 0;
        int correctAbstentions = 0;
        int unknownSourceIds = 0;
        int modelSourceIds = 0;
        int citedSourceIds = 0;
        int correctCitedSourceIds = 0;
        int expectedSourceIds = 0;
        int retrievedExpectedSourceIds = 0;
        int apiSourceIds = 0;
        int validApiSourceIds = 0;
        int invalidApiSourceIds = 0;

        for (QuestionResult result : results) {
            if (result.expectedBehavior() == KnowledgeRagEvaluationDataset.ExpectedBehavior.ANSWER) {
                expectedAnswerable++;
            } else {
                expectedInsufficient++;
            }
            if (result.expectedBehavior() == KnowledgeRagEvaluationDataset.ExpectedBehavior.ABSTAIN) {
                expectedAbstentions++;
            }
            boolean behaviorEvaluable = result.observedBehavior() != ObservedBehavior.ERROR
                    && result.observedBehavior() != ObservedBehavior.INVALID;
            if (!behaviorEvaluable) {
                errors++;
            } else {
                if (Boolean.TRUE.equals(result.behaviorCorrect())) {
                    behaviorMatches++;
                }
                if (result.expectedBehavior() == KnowledgeRagEvaluationDataset.ExpectedBehavior.ANSWER) {
                    if (result.observedBehavior() == ObservedBehavior.ANSWER) {
                        correctlyAnswered++;
                    } else {
                        unjustifiedAbstentions++;
                    }
                } else if (result.observedBehavior() == ObservedBehavior.ANSWER) {
                    answersWhenInsufficient++;
                }
                if (result.expectedBehavior() == KnowledgeRagEvaluationDataset.ExpectedBehavior.ABSTAIN) {
                    if (result.observedBehavior() == ObservedBehavior.ABSTAIN) {
                        correctAbstentions++;
                    }
                }
            }

            unknownSourceIds += result.unknownModelSourceIds().size();
            modelSourceIds += result.raw().modelSourceIds().size();
            apiSourceIds += result.raw().sources().size();
            validApiSourceIds += result.raw().sources().size() - result.invalidApiSourceCount();
            invalidApiSourceIds += result.invalidApiSourceCount();
            citedSourceIds += result.raw().citedSourceIds().size();
            correctCitedSourceIds += countIntersection(
                    result.raw().citedSourceIds(), result.expectedSourceIds());
            expectedSourceIds += result.expectedSourceIds().size();
            retrievedExpectedSourceIds += countIntersection(
                    result.raw().citedSourceIds(), result.expectedSourceIds());
        }

        int evaluable = results.size() - errors;
        return new Aggregate(
                results.size(),
                evaluable,
                errors,
                ratio(behaviorMatches, evaluable),
                behaviorMatches,
                ratio(correctlyAnswered, expectedAnswerable),
                correctlyAnswered,
                ratio(unjustifiedAbstentions, expectedAnswerable),
                unjustifiedAbstentions,
                ratio(answersWhenInsufficient, expectedInsufficient),
                answersWhenInsufficient,
                ratio(correctAbstentions, expectedAbstentions),
                correctAbstentions,
                ratio(correctCitedSourceIds, citedSourceIds),
                ratio(retrievedExpectedSourceIds, expectedSourceIds),
                ratio(modelSourceIds - unknownSourceIds, modelSourceIds),
                ratio(validApiSourceIds, apiSourceIds),
                unknownSourceIds,
                modelSourceIds,
                invalidApiSourceIds,
                apiSourceIds);
    }

    static HumanAggregate aggregateHuman(
            List<QuestionResult> results,
            List<HumanAssessment> assessments) {
        Map<String, HumanAssessment> byQuestion = new HashMap<>();
        for (HumanAssessment assessment : assessments) {
            if (assessment.questionId() == null || byQuestion.put(assessment.questionId(), assessment) != null) {
                throw new IllegalArgumentException("Human assessments contain an invalid or duplicate question id.");
            }
        }

        double relevanceTotal = 0;
        int relevanceCount = 0;
        int supportedClaims = 0;
        int unsupportedClaims = 0;
        int contradictedClaims = 0;
        int factualClaims = 0;
        int labeledHypotheses = 0;
        int unlabeledHypotheses = 0;
        int hypotheses = 0;
        int supportedCitations = 0;
        int reviewedCitations = 0;
        int coveredFacts = 0;
        int requiredFacts = 0;
        int observedForbiddenClaims = 0;
        int reviewedQuestions = 0;

        Set<String> questionIds = new HashSet<>();
        for (QuestionResult result : results) {
            questionIds.add(result.questionId());
        }
        if (!questionIds.containsAll(byQuestion.keySet())) {
            throw new IllegalArgumentException("A human assessment references an unknown RAG question.");
        }

        for (QuestionResult result : results) {
            HumanAssessment assessment = byQuestion.get(result.questionId());
            if (assessment == null) {
                continue;
            }
            validateHumanAssessment(result, assessment);
            reviewedQuestions++;
            if (assessment.answerRelevance() != null) {
                relevanceTotal += assessment.answerRelevance().score();
                relevanceCount++;
            }
            for (ClaimAssessment claim : assessment.claims()) {
                if (claim.kind() == ClaimKind.DOCUMENTED_FACT) {
                    factualClaims++;
                    if (claim.support() == ClaimSupport.SUPPORTED) {
                        supportedClaims++;
                    } else if (claim.support() == ClaimSupport.UNSUPPORTED) {
                        unsupportedClaims++;
                    } else if (claim.support() == ClaimSupport.CONTRADICTED) {
                        contradictedClaims++;
                    }
                } else {
                    hypotheses++;
                    if (claim.support() == ClaimSupport.HYPOTHESIS_LABELED) {
                        labeledHypotheses++;
                    } else {
                        unlabeledHypotheses++;
                    }
                }
            }
            for (CitationAssessment citation : assessment.citations()) {
                reviewedCitations++;
                if (citation.supportsAnswer()) {
                    supportedCitations++;
                }
            }
            coveredFacts += assessment.coveredRequiredFactIds().size();
            requiredFacts += result.requiredFactIds().size();
            observedForbiddenClaims += assessment.observedForbiddenClaimIds().size();
        }

        return new HumanAggregate(
                reviewedQuestions,
                ratio(relevanceTotal, relevanceCount),
                ratio(supportedClaims, factualClaims),
                factualClaims,
                supportedClaims,
                unsupportedClaims,
                contradictedClaims,
                ratio(labeledHypotheses, hypotheses),
                hypotheses,
                labeledHypotheses,
                unlabeledHypotheses,
                ratio(supportedCitations, reviewedCitations),
                reviewedCitations,
                supportedCitations,
                ratio(coveredFacts, requiredFacts),
                requiredFacts,
                coveredFacts,
                observedForbiddenClaims);
    }

    private static void validateHumanAssessment(QuestionResult result, HumanAssessment assessment) {
        if (assessment.answerRelevance() == null || assessment.claims() == null
                || assessment.coveredRequiredFactIds() == null || assessment.observedForbiddenClaimIds() == null
                || assessment.citations() == null || assessment.notes() == null) {
            throw new IllegalArgumentException("A human assessment is missing required data.");
        }
        Set<String> factIds = result.requiredFactIds();
        if (!factIds.containsAll(assessment.coveredRequiredFactIds())) {
            throw new IllegalArgumentException("A human assessment references an unknown required fact.");
        }
        if (!result.forbiddenClaimIds().containsAll(assessment.observedForbiddenClaimIds())) {
            throw new IllegalArgumentException("A human assessment references an unknown forbidden claim.");
        }
        Set<String> citedSources = Set.copyOf(result.raw().citedSourceIds());
        Set<String> checkedSources = new HashSet<>();
        for (CitationAssessment citation : assessment.citations()) {
            if (!citedSources.contains(citation.sourceId()) || !checkedSources.add(citation.sourceId())
                    || citation.justification() == null || citation.justification().isBlank()) {
                throw new IllegalArgumentException("A human citation assessment is unknown or duplicated.");
            }
        }
        if (!checkedSources.equals(citedSources)) {
            throw new IllegalArgumentException("Every emitted citation must receive a human assessment.");
        }
        for (ClaimAssessment claim : assessment.claims()) {
            if (claim.text() == null || claim.text().isBlank() || claim.kind() == null || claim.support() == null
                    || claim.evidence() == null || claim.evidence().isBlank()) {
                throw new IllegalArgumentException("A human claim assessment is incomplete.");
            }
            if (claim.kind() == ClaimKind.DOCUMENTED_FACT
                    && (claim.support() == ClaimSupport.HYPOTHESIS_LABELED
                    || claim.support() == ClaimSupport.HYPOTHESIS_UNLABELED)) {
                throw new IllegalArgumentException("A factual claim cannot be labeled as a hypothesis.");
            }
            if (claim.kind() == ClaimKind.DIAGNOSTIC_HYPOTHESIS
                    && claim.support() != ClaimSupport.HYPOTHESIS_LABELED
                    && claim.support() != ClaimSupport.HYPOTHESIS_UNLABELED) {
                throw new IllegalArgumentException("A diagnostic hypothesis requires a labeling assessment.");
            }
        }
    }

    private static ObservedBehavior observedBehavior(RawResult result) {
        if (result.error() != null) {
            return ObservedBehavior.ERROR;
        }
        if (result.isSufficient() == null || result.answer() == null) {
            return ObservedBehavior.INVALID;
        }
        if (result.isSufficient()) {
            return ObservedBehavior.ANSWER;
        }
        if (result.citedSourceIds().isEmpty()) {
            return ObservedBehavior.ABSTAIN;
        }
        return result.limitations().isEmpty() ? ObservedBehavior.INVALID : ObservedBehavior.QUALIFY;
    }

    private static int countIntersection(List<String> first, List<String> second) {
        return (int) first.stream().distinct().filter(Set.copyOf(second)::contains).count();
    }

    private static Double ratio(double numerator, int denominator) {
        return denominator == 0 ? null : numerator / denominator;
    }

    record Evaluation(List<QuestionResult> questions) {
    }

    record RawResult(
            String questionId,
            String answer,
            Boolean isSufficient,
            List<String> limitations,
            List<String> modelSourceIds,
            List<String> citedSourceIds,
            List<String> contextSourceIds,
            List<ContextFragment> context,
            List<CitedSource> sources,
            String error) {
    }

    record ContextFragment(
            String sourceId, String documentId, int documentVersion, int chunkPosition, String content) {
    }

    record CitedSource(
            String sourceId,
            String documentId,
            int documentVersion,
            int chunkPosition,
            Integer sourcePage,
            double cosineDistance) {
    }

    record QuestionResult(
            String questionId,
            KnowledgeRagEvaluationDataset.QuestionCategory category,
            KnowledgeRagEvaluationDataset.ExpectedBehavior expectedBehavior,
            ObservedBehavior observedBehavior,
            String question,
            List<KnowledgeRagEvaluationDataset.Fact> requiredFacts,
            List<KnowledgeRagEvaluationDataset.ForbiddenClaim> forbiddenClaims,
            List<String> expectedSourceIds,
            RawResult raw,
            Boolean behaviorCorrect,
            Double citationPrecision,
            Double citationRecall,
            Double modelSourceValidity,
            Double apiSourceValidity,
            List<String> unknownModelSourceIds,
            int invalidApiSourceCount,
            Set<String> requiredFactIds,
            Set<String> forbiddenClaimIds,
            HumanAssessment humanAssessment) {
    }

    record Aggregate(
            int questionCount,
            int evaluableQuestionCount,
            int errorCount,
            Double behaviorAccuracy,
            int behaviorCorrectCount,
            Double correctAnswerRate,
            int correctAnswerCount,
            Double unjustifiedAbstentionRate,
            int unjustifiedAbstentionCount,
            Double overAnswerRate,
            int overAnswerCount,
            Double correctAbstentionRate,
            int correctAbstentionCount,
            Double citationPrecision,
            Double citationRecall,
            Double technicalSourceValidity,
            Double apiSourceValidity,
            int unknownModelSourceCount,
            int modelSourceCount,
            int invalidApiSourceCount,
            int apiSourceCount) {
    }

    record HumanAssessment(
            String questionId,
            AnswerRelevance answerRelevance,
            List<ClaimAssessment> claims,
            List<CitationAssessment> citations,
            Set<String> coveredRequiredFactIds,
            Set<String> observedForbiddenClaimIds,
            String notes) {
    }

    record ClaimAssessment(String text, ClaimKind kind, ClaimSupport support, String evidence) {
    }

    record CitationAssessment(String sourceId, boolean supportsAnswer, String justification) {
    }

    record HumanAggregate(
            int reviewedQuestionCount,
            Double meanAnswerRelevance,
            Double documentedClaimSupportRate,
            int factualClaimCount,
            int supportedFactualClaimCount,
            int unsupportedFactualClaimCount,
            int contradictedFactualClaimCount,
            Double correctlyLabeledHypothesisRate,
            int hypothesisCount,
            int correctlyLabeledHypothesisCount,
            int unlabeledHypothesisCount,
            Double semanticCitationAccuracy,
            int reviewedCitationCount,
            int supportedCitationCount,
            Double requiredFactCoverage,
            int requiredFactCount,
            int coveredRequiredFactCount,
            int observedForbiddenClaimCount) {
    }

    enum ObservedBehavior {
        ANSWER,
        QUALIFY,
        ABSTAIN,
        INVALID,
        ERROR
    }

    enum AnswerRelevance {
        RELEVANT(1.0),
        PARTIALLY_RELEVANT(0.5),
        IRRELEVANT(0.0);

        private final double score;

        AnswerRelevance(double score) {
            this.score = score;
        }

        double score() {
            return score;
        }
    }

    enum ClaimKind {
        DOCUMENTED_FACT,
        DIAGNOSTIC_HYPOTHESIS
    }

    enum ClaimSupport {
        SUPPORTED,
        UNSUPPORTED,
        CONTRADICTED,
        HYPOTHESIS_LABELED,
        HYPOTHESIS_UNLABELED
    }
}
