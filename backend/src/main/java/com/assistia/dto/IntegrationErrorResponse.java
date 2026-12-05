package com.assistia.dto;

public record IntegrationErrorResponse(
        int status,
        String error,
        String code,
        String message,
        String path) {
}
