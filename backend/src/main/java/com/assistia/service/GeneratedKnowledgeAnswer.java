package com.assistia.service;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

public record GeneratedKnowledgeAnswer(
        @NotBlank @Size(max = 8000) String answer,
        @NotNull Boolean isSufficient,
        @NotNull @Size(max = 8) List<@NotBlank @Size(max = 1000) String> limitations,
        @NotNull @Size(max = 20) List<@Positive Long> sourceIds) {
}
