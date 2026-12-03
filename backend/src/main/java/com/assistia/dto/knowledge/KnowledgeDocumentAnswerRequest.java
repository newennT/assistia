package com.assistia.dto.knowledge;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record KnowledgeDocumentAnswerRequest(
        @NotBlank @Size(max = 4000) String question) {
}
