package com.assistia.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class DiagnosticEvaluationModelConfigurationTest {
    @Test
    void explicitEvaluationModelOverrideTakesPrecedence() {
        assertThat(DiagnosticAgentEvaluationTest.resolveEvaluationModel(
                "gemini-explicit-test",
                "gemini-application-test"))
                .isEqualTo("gemini-explicit-test");
    }

    @Test
    void applicationModelIsUsedWhenNoExplicitOverrideExists() {
        assertThat(DiagnosticAgentEvaluationTest.resolveEvaluationModel(
                null,
                "gemini-application-test"))
                .isEqualTo("gemini-application-test");
    }

    @Test
    void defaultModelMatchesTheApplicationDefault() {
        assertThat(DiagnosticAgentEvaluationTest.resolveEvaluationModel(null, null))
                .isEqualTo("gemini-3.6-flash");
    }
}
