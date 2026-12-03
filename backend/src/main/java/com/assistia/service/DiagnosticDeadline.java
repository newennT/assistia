package com.assistia.service;

import java.time.Duration;

public final class DiagnosticDeadline {
    private final long deadlineNanos;

    public DiagnosticDeadline(Duration duration) {
        if (duration == null || duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException("The diagnostic deadline must be positive.");
        }
        deadlineNanos = System.nanoTime() + duration.toNanos();
    }

    public void check() {
        if (System.nanoTime() >= deadlineNanos) {
            throw new DiagnosticDeadlineExceededException();
        }
    }

    public void requireTime(Duration operationTimeout) {
        if (operationTimeout == null || operationTimeout.isNegative() || operationTimeout.isZero()) {
            throw new IllegalArgumentException("The operation timeout must be positive.");
        }
        if (deadlineNanos - System.nanoTime() <= operationTimeout.toNanos()) {
            throw new DiagnosticDeadlineExceededException();
        }
    }
}
