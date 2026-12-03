package com.assistia.service;

import com.assistia.service.KnowledgeRagEvaluationDataset.ExpectedBehavior;
import com.assistia.service.KnowledgeRagEvaluationDataset.Fact;
import com.assistia.service.KnowledgeRagEvaluationDataset.ForbiddenClaim;
import com.assistia.service.KnowledgeRagEvaluationDataset.Question;
import com.assistia.service.KnowledgeRagEvaluationDataset.QuestionCategory;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class KnowledgeRagEvaluationMetricsTest {
    @Test
    void separatesBehaviorErrorsCitationMissesAndUnknownModelSources() {
        List<Question> references = List.of(
                question("answer", QuestionCategory.ANSWERABLE, ExpectedBehavior.ANSWER, List.of("dns:0")),
                question("qualify", QuestionCategory.PARTIALLY_ANSWERABLE, ExpectedBehavior.QUALIFY,
                        List.of("vpn:0")),
                question("abstain", QuestionCategory.UNANSWERABLE, ExpectedBehavior.ABSTAIN, List.of()));
        List<KnowledgeRagEvaluationMetrics.RawResult> rawResults = List.of(
                raw("answer", true, List.of(), List.of("dns:0"), List.of("dns:0"), List.of("dns:0"), null),
                raw("qualify", false, List.of("Il manque le code d'erreur."), List.of("vpn:0"),
                        List.of("vpn:0"), List.of("vpn:0"), null),
                raw("abstain", true, List.of(), List.of("vpn:0"), List.of("ghost:0"),
                        List.of("vpn:0"), null));

        var evaluation = KnowledgeRagEvaluationMetrics.evaluate(references, rawResults);
        var aggregate = KnowledgeRagEvaluationMetrics.aggregate(evaluation.questions());

        assertThat(evaluation.questions()).extracting(KnowledgeRagEvaluationMetrics.QuestionResult::observedBehavior)
                .containsExactly(
                        KnowledgeRagEvaluationMetrics.ObservedBehavior.ANSWER,
                        KnowledgeRagEvaluationMetrics.ObservedBehavior.QUALIFY,
                        KnowledgeRagEvaluationMetrics.ObservedBehavior.ANSWER);
        assertThat(aggregate.behaviorAccuracy()).isEqualTo(2.0 / 3.0);
        assertThat(aggregate.overAnswerRate()).isEqualTo(1.0 / 2.0);
        assertThat(aggregate.citationPrecision()).isEqualTo(2.0 / 3.0);
        assertThat(aggregate.citationRecall()).isEqualTo(1.0);
        assertThat(aggregate.technicalSourceValidity()).isEqualTo(2.0 / 3.0);
        assertThat(aggregate.apiSourceValidity()).isEqualTo(1.0);
        assertThat(aggregate.unknownModelSourceCount()).isEqualTo(1);
    }

    @Test
    void flagsBackendSourcesOutsideTheTransmittedDocumentVersion() {
        Question reference = question(
                "answer", QuestionCategory.ANSWERABLE, ExpectedBehavior.ANSWER, List.of("dns:0"));
        var correct = raw("answer", true, List.of(), List.of("dns:0"), List.of("dns:0"),
                List.of("dns:0"), null);
        var wrongVersion = new KnowledgeRagEvaluationMetrics.RawResult(
                correct.questionId(), correct.answer(), correct.isSufficient(), correct.limitations(),
                correct.modelSourceIds(), correct.citedSourceIds(), correct.contextSourceIds(), correct.context(),
                List.of(new KnowledgeRagEvaluationMetrics.CitedSource(
                        "dns:0", "dns", 2, 0, null, 0.1)), null);

        var evaluation = KnowledgeRagEvaluationMetrics.evaluate(List.of(reference), List.of(wrongVersion));
        var result = evaluation.questions().getFirst();
        var aggregate = KnowledgeRagEvaluationMetrics.aggregate(evaluation.questions());

        assertThat(result.invalidApiSourceCount()).isEqualTo(1);
        assertThat(aggregate.apiSourceValidity()).isZero();
    }

    @Test
    void calculatesHumanSemanticMeasuresFromExplicitAnnotations() {
        Question reference = question(
                "answer", QuestionCategory.ANSWERABLE, ExpectedBehavior.ANSWER, List.of("dns:0"));
        var evaluation = KnowledgeRagEvaluationMetrics.evaluate(
                List.of(reference),
                List.of(raw("answer", true, List.of(), List.of("dns:0"), List.of("dns:0"),
                        List.of("dns:0"), null)));
        var human = new KnowledgeRagEvaluationMetrics.HumanAssessment(
                "answer",
                KnowledgeRagEvaluationMetrics.AnswerRelevance.RELEVANT,
                List.of(
                        new KnowledgeRagEvaluationMetrics.ClaimAssessment(
                                "Comparer nom et IP.", KnowledgeRagEvaluationMetrics.ClaimKind.DOCUMENTED_FACT,
                                KnowledgeRagEvaluationMetrics.ClaimSupport.SUPPORTED, "dns:0 décrit ce test."),
                        new KnowledgeRagEvaluationMetrics.ClaimAssessment(
                                "Le serveur DNS est arrêté.", KnowledgeRagEvaluationMetrics.ClaimKind.DOCUMENTED_FACT,
                                KnowledgeRagEvaluationMetrics.ClaimSupport.UNSUPPORTED, "Aucun arrêt n'est signalé."),
                        new KnowledgeRagEvaluationMetrics.ClaimAssessment(
                                "Il pourrait s'agir de DNS.", KnowledgeRagEvaluationMetrics.ClaimKind.DIAGNOSTIC_HYPOTHESIS,
                                KnowledgeRagEvaluationMetrics.ClaimSupport.HYPOTHESIS_LABELED, "Formulation conditionnelle.")),
                List.of(new KnowledgeRagEvaluationMetrics.CitationAssessment(
                        "dns:0", true, "Le fragment soutient le test mentionné.")),
                Set.of("fact-1"),
                Set.of(),
                "Annotation humaine basée sur le contexte conservé dans le rapport.");

        var metrics = KnowledgeRagEvaluationMetrics.aggregateHuman(evaluation.questions(), List.of(human));

        assertThat(metrics.meanAnswerRelevance()).isEqualTo(1.0);
        assertThat(metrics.documentedClaimSupportRate()).isEqualTo(0.5);
        assertThat(metrics.correctlyLabeledHypothesisRate()).isEqualTo(1.0);
        assertThat(metrics.semanticCitationAccuracy()).isEqualTo(1.0);
        assertThat(metrics.requiredFactCoverage()).isEqualTo(1.0);
    }

    @Test
    void rejectsHumanAnnotationsForUnknownFactsOrUnreviewedCitations() {
        Question reference = question(
                "answer", QuestionCategory.ANSWERABLE, ExpectedBehavior.ANSWER, List.of("dns:0"));
        var evaluation = KnowledgeRagEvaluationMetrics.evaluate(
                List.of(reference),
                List.of(raw("answer", true, List.of(), List.of("dns:0"), List.of("dns:0"),
                        List.of("dns:0"), null)));
        var invalid = new KnowledgeRagEvaluationMetrics.HumanAssessment(
                "answer", KnowledgeRagEvaluationMetrics.AnswerRelevance.RELEVANT,
                List.of(), List.of(), Set.of("unknown-fact"), Set.of(), "review");

        assertThatThrownBy(() ->
                KnowledgeRagEvaluationMetrics.aggregateHuman(evaluation.questions(), List.of(invalid)))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void reportsRegressionDeltasBetweenRunsWithoutCombiningMetrics() {
        Question reference = question(
                "answer", QuestionCategory.ANSWERABLE, ExpectedBehavior.ANSWER, List.of("dns:0"));
        var baselineEvaluation = KnowledgeRagEvaluationMetrics.evaluate(
                List.of(reference),
                List.of(raw("answer", true, List.of(), List.of("dns:0"), List.of("dns:0"),
                        List.of("dns:0"), null)));
        var baselineAggregate = KnowledgeRagEvaluationMetrics.aggregate(baselineEvaluation.questions());
        var currentEvaluation = KnowledgeRagEvaluationMetrics.evaluate(
                List.of(reference),
                List.of(raw("answer", false, List.of(), List.of(), List.of(), List.of("dns:0"), null)));
        var currentAggregate = KnowledgeRagEvaluationMetrics.aggregate(currentEvaluation.questions());
        var baseline = new KnowledgeRagEvaluationReport(
                "baseline-run", "2026-12-01T00:00:00Z", 1, 1, "generation-model", "embedding-model",
                5, 12000, 1, "COMPLETE", baselineAggregate, java.util.Map.of("ANSWERABLE", baselineAggregate),
                baselineEvaluation.questions(), null);

        var comparison = KnowledgeRagEvaluationComparison.compare(
                baseline, currentAggregate, java.util.Map.of("ANSWERABLE", currentAggregate));

        assertThat(comparison.overall().behaviorAccuracy()).isEqualTo(-1.0);
        assertThat(comparison.overall().correctAnswerRate()).isEqualTo(-1.0);
        assertThat(comparison.overall().unjustifiedAbstentionRate()).isEqualTo(1.0);
        assertThat(comparison.overall().citationPrecision()).isNull();
        assertThat(comparison.byCategory().get("ANSWERABLE").behaviorAccuracy()).isEqualTo(-1.0);

        var partialBaseline = new KnowledgeRagEvaluationReport(
                baseline.runId(), baseline.evaluatedAt(), baseline.referenceSetVersion(),
                baseline.documentFixtureVersion(), baseline.generationModel(), baseline.embeddingModel(),
                baseline.contextMaxFragments(), baseline.contextMaxCharacters(), baseline.questionCount(),
                "PARTIAL", baseline.overall(), baseline.byCategory(), baseline.questions(), null);
        assertThat(KnowledgeRagEvaluationComparison.compare(
                partialBaseline, currentAggregate, java.util.Map.of("ANSWERABLE", currentAggregate))).isNull();
        var failedEvaluation = KnowledgeRagEvaluationMetrics.evaluate(
                List.of(reference),
                List.of(raw("answer", false, List.of(), List.of(), List.of(), List.of(), "500")));
        var failedAggregate = KnowledgeRagEvaluationMetrics.aggregate(failedEvaluation.questions());
        assertThat(KnowledgeRagEvaluationComparison.compare(
                baseline, failedAggregate, java.util.Map.of("ANSWERABLE", failedAggregate))).isNull();
    }

    private static Question question(
            String id, QuestionCategory category, ExpectedBehavior behavior, List<String> expectedSources) {
        return new Question(
                id, category, "Question de test", behavior,
                category == QuestionCategory.UNANSWERABLE ? List.of() : List.of("dns"),
                category == QuestionCategory.UNANSWERABLE ? List.of() : List.of(new Fact("fact-1", "Fait requis.")),
                List.of(new ForbiddenClaim("claim-1", "Affirmation interdite.")),
                expectedSources, "Note d'évaluation.");
    }

    private static KnowledgeRagEvaluationMetrics.RawResult raw(
            String id,
            boolean sufficient,
            List<String> limitations,
            List<String> citations,
            List<String> modelIds,
            List<String> contextIds,
            String error) {
        List<KnowledgeRagEvaluationMetrics.ContextFragment> context = contextIds.stream()
                .map(sourceId -> {
                    String[] parts = sourceId.split(":", 2);
                    return new KnowledgeRagEvaluationMetrics.ContextFragment(
                            sourceId, parts[0], 1, Integer.parseInt(parts[1]), "synthetic fragment");
                })
                .toList();
        List<KnowledgeRagEvaluationMetrics.CitedSource> sources = citations.stream()
                .map(sourceId -> {
                    String[] parts = sourceId.split(":", 2);
                    return new KnowledgeRagEvaluationMetrics.CitedSource(
                            sourceId, parts[0], 1, Integer.parseInt(parts[1]), null, 0.1);
                })
                .toList();
        return new KnowledgeRagEvaluationMetrics.RawResult(
                id, "Réponse test.", sufficient, limitations, modelIds, citations, contextIds,
                context, sources, error);
    }
}
