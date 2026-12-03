package com.assistia.service;

public interface DiagnosticGenerationProvider {
    GeneratedDiagnostic generate(
            String question,
            DiagnosticToolExecutor.TicketRecord currentTicket,
            DiagnosticToolExecutor.Session session,
            DiagnosticDeadline deadline);
}
