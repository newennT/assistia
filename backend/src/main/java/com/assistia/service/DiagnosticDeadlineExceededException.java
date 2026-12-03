package com.assistia.service;

public final class DiagnosticDeadlineExceededException extends RuntimeException {
    public DiagnosticDeadlineExceededException() {
        super("The diagnostic execution deadline was exceeded.");
    }
}
