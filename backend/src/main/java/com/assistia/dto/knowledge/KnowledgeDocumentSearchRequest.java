package com.assistia.dto.knowledge;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KnowledgeDocumentSearchRequest(
        @NotBlank @Size(max = 4000) String question,
        @Min(1) @Max(20) Integer limit) {
    public static final int DEFAULT_LIMIT = 5;

    public KnowledgeDocumentSearchRequest {
        if (limit == null) {
            limit = DEFAULT_LIMIT;
        }
    }
}
