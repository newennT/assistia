package com.assistia.dto.diagnostic;

import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketStatus;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record DiagnosticResponse(
        @NotNull @Positive Long ticketId,
        @NotNull TicketCategory category,
        @NotBlank @Size(max = 4000) String summary,
        @NotNull @Size(max = 20) List<@NotNull @Valid KnownFact> knownFacts,
        @NotNull @Size(max = 8) List<@NotNull @Valid PossibleCause> possibleCauses,
        @NotNull @Size(max = 12) List<@NotNull @Valid DiagnosticStep> diagnosticSteps,
        @NotNull @Size(max = 12) List<@NotBlank @Size(max = 500) String> missingInformation,
        @NotNull @Size(max = 8) List<@NotBlank @Size(max = 1000) String> limitations,
        boolean technicalChecksPerformed,
        @NotNull @Size(min = 1, max = 8) List<@NotBlank @Size(max = 500) String> notPerformed,
        @NotNull @Size(max = 30) List<@NotNull @Valid DiagnosticSource> sources) {

    public record KnownFact(
            @NotBlank @Size(max = 1000) String statement,
            @NotNull @Size(min = 1, max = 10) List<@NotBlank @Size(max = 120) String> sourceIds) {
    }

    public record PossibleCause(
            @NotBlank @Size(max = 1000) String description,
            @NotNull SupportLevel supportLevel,
            @NotNull @Size(min = 1, max = 6) List<@NotNull @Valid Evidence> evidence) {
    }

    public record Evidence(
            @NotBlank @Size(max = 1000) String statement,
            @NotNull @Size(min = 1, max = 10) List<@NotBlank @Size(max = 120) String> sourceIds) {
    }

    public record DiagnosticStep(
            @Positive int order,
            @NotBlank @Size(max = 200) String title,
            @NotBlank @Size(max = 1000) String objective,
            @NotBlank @Size(max = 1000) String expectedResult,
            @NotBlank @Size(max = 1000) String interpretation,
            @NotBlank @Size(max = 1000) String nextAction,
            @NotNull @Size(max = 10) List<@NotBlank @Size(max = 120) String> sourceIds) {
    }

    public record DiagnosticSource(
            @NotBlank @Size(max = 120) String id,
            @NotNull SourceType type,
            @NotBlank @Size(max = 255) String title,
            Long ticketId,
            TicketStatus ticketStatus,
            Long documentId,
            Integer documentVersion,
            Long chunkId,
            Integer chunkPosition,
            Integer sourcePage,
            Double cosineDistance) {
    }

    public enum SupportLevel {
        POSSIBLE,
        PLAUSIBLE,
        WELL_SUPPORTED
    }

    public enum SourceType {
        CURRENT_TICKET,
        SIMILAR_TICKET,
        DOCUMENTATION
    }
}
