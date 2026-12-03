package com.assistia.service;

import com.assistia.dto.diagnostic.DiagnosticResponse;
import com.assistia.dto.diagnostic.DiagnosticResponse.DiagnosticSource;
import com.assistia.entity.Ticket;
import com.assistia.entity.UserRole;
import jakarta.persistence.EntityNotFoundException;
import jakarta.validation.Validator;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

@Service
public class DiagnosticOrchestrationService {
    private static final int MAX_QUESTION_LENGTH = 2000;
    private static final int MAX_TICKET_DESCRIPTION_LENGTH = 12_000;
    private static final int MAX_REFERENCED_SOURCES = 30;
    private static final String NO_SYSTEM_CHECKS =
            "Aucune vérification directe sur poste, serveur ou réseau n'a été exécutée par l'agent.";

    private final TicketService ticketService;
    private final DiagnosticToolExecutor toolExecutor;
    private final ObjectProvider<DiagnosticGenerationProvider> providerProvider;
    private final Validator validator;
    private final long timeoutMillis;

    public DiagnosticOrchestrationService(
            TicketService ticketService,
            DiagnosticToolExecutor toolExecutor,
            ObjectProvider<DiagnosticGenerationProvider> providerProvider,
            Validator validator,
            @Value("${assistia.diagnostic.timeout-ms:90000}") long timeoutMillis) {
        if (timeoutMillis < 1000 || timeoutMillis > 300_000) {
            throw new IllegalArgumentException("The diagnostic timeout must be between 1000 and 300000 ms.");
        }
        this.ticketService = ticketService;
        this.toolExecutor = toolExecutor;
        this.providerProvider = providerProvider;
        this.validator = validator;
        this.timeoutMillis = timeoutMillis;
    }

    public DiagnosticResponse diagnose(Long ticketId, String question, Long userId, UserRole role) {
        if (ticketId == null || ticketId <= 0 || userId == null || userId <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La demande de diagnostic est invalide.");
        }
        if (role != UserRole.TECHNICIAN && role != UserRole.ADMIN) {
            throw new AccessDeniedException("Accès refusé.");
        }
        if (question != null && (question.length() > MAX_QUESTION_LENGTH || containsUnsupportedControl(question))) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "La question de diagnostic est invalide.");
        }

        DiagnosticDeadline deadline = new DiagnosticDeadline(Duration.ofMillis(timeoutMillis));
        deadline.check();
        Ticket ticket = ticketService.getTicketById(ticketId);
        deadline.check();
        if (ticket.getDescription() == null || ticket.getDescription().isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "Le ticket ne contient pas de description exploitable.");
        }
        if (ticket.getDescription().length() > MAX_TICKET_DESCRIPTION_LENGTH) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "La description du ticket est trop longue pour un diagnostic.");
        }

        DiagnosticGenerationProvider provider = providerProvider.getIfAvailable();
        if (provider == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
                    "Le service de diagnostic assisté n'est pas configuré.");
        }
        DiagnosticToolExecutor.Session session = toolExecutor.openSession(ticket, userId, role);
        String normalizedQuestion = question == null || question.isBlank()
                ? "Aide au diagnostic du problème décrit dans le ticket."
                : question.strip();

        final GeneratedDiagnostic generated;
        try {
            generated = provider.generate(normalizedQuestion, session.initialTicket(), session, deadline);
            deadline.check();
        } catch (DiagnosticDeadlineExceededException exception) {
            throw new ResponseStatusException(
                    HttpStatus.GATEWAY_TIMEOUT, "Le délai maximal du diagnostic est dépassé.");
        } catch (GeminiProviderException exception) {
            throw providerError(exception.getStatusCode());
        } catch (InvalidGeminiResponseException exception) {
            throw invalidResponse();
        } catch (RuntimeException exception) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "Le service de diagnostic est momentanément indisponible.");
        }

        return associateSources(ticket, generated, session);
    }

    private DiagnosticResponse associateSources(
            Ticket ticket,
            GeneratedDiagnostic generated,
            DiagnosticToolExecutor.Session session) {
        if (generated == null || !validator.validate(generated).isEmpty()) {
            throw invalidResponse();
        }

        LinkedHashSet<String> referencedSourceIds = new LinkedHashSet<>();
        generated.knownFacts().forEach(fact -> referencedSourceIds.addAll(fact.sourceIds()));
        generated.possibleCauses().forEach(cause ->
                cause.evidence().forEach(evidence -> referencedSourceIds.addAll(evidence.sourceIds())));
        generated.diagnosticSteps().forEach(step -> referencedSourceIds.addAll(step.sourceIds()));

        Set<String> exposedSourceIds = session.exposedSources().stream()
                .map(DiagnosticSource::id)
                .collect(java.util.stream.Collectors.toSet());
        if (referencedSourceIds.size() > MAX_REFERENCED_SOURCES
                || !exposedSourceIds.containsAll(referencedSourceIds)
                || !hasSequentialSteps(generated.diagnosticSteps())) {
            throw invalidResponse();
        }
        List<DiagnosticSource> sources = referencedSourceIds.stream()
                .map(session::source)
                .toList();

        List<String> limitations = new ArrayList<>(generated.limitations());
        if (sources.isEmpty()) {
            if (limitations.size() == 8) {
                throw invalidResponse();
            }
            limitations.add("Aucune source vérifiable n'a été citée dans le diagnostic.");
        }
        DiagnosticResponse response = new DiagnosticResponse(
                ticket.getId(),
                ticket.getCategory(),
                generated.summary().strip(),
                generated.knownFacts().stream()
                        .map(fact -> new DiagnosticResponse.KnownFact(
                                fact.statement().strip(), List.copyOf(new LinkedHashSet<>(fact.sourceIds()))))
                        .toList(),
                generated.possibleCauses().stream()
                        .map(cause -> new DiagnosticResponse.PossibleCause(
                                cause.description().strip(),
                                cause.supportLevel(),
                                cause.evidence().stream()
                                        .map(evidence -> new DiagnosticResponse.Evidence(
                                                evidence.statement().strip(),
                                                List.copyOf(new LinkedHashSet<>(evidence.sourceIds()))))
                                        .toList()))
                        .toList(),
                generated.diagnosticSteps().stream()
                        .map(step -> new DiagnosticResponse.DiagnosticStep(
                                step.order(),
                                step.title().strip(),
                                step.objective().strip(),
                                step.expectedResult().strip(),
                                step.interpretation().strip(),
                                step.nextAction().strip(),
                                List.copyOf(new LinkedHashSet<>(step.sourceIds()))))
                        .toList(),
                generated.missingInformation().stream().map(String::strip).toList(),
                limitations.stream().map(String::strip).distinct().toList(),
                false,
                List.of(NO_SYSTEM_CHECKS),
                sources);
        if (!validator.validate(response).isEmpty()) {
            throw invalidResponse();
        }
        return response;
    }

    private boolean hasSequentialSteps(List<GeneratedDiagnostic.DiagnosticStep> steps) {
        for (int index = 0; index < steps.size(); index++) {
            if (steps.get(index).order() != index + 1) {
                return false;
            }
        }
        return true;
    }

    private boolean containsUnsupportedControl(String value) {
        return value.codePoints().anyMatch(codePoint ->
                Character.isISOControl(codePoint)
                        && codePoint != '\n'
                        && codePoint != '\r'
                        && codePoint != '\t');
    }

    private ResponseStatusException invalidResponse() {
        return new ResponseStatusException(
                HttpStatus.BAD_GATEWAY, "Le modèle a renvoyé un diagnostic structuré invalide.");
    }

    private ResponseStatusException providerError(int statusCode) {
        if (statusCode == 429) {
            return new ResponseStatusException(
                    HttpStatus.TOO_MANY_REQUESTS, "La limite temporaire de requêtes Gemini est atteinte.");
        }
        if (statusCode == 408 || statusCode == 504) {
            return new ResponseStatusException(
                    HttpStatus.GATEWAY_TIMEOUT, "Gemini n'a pas répondu à temps.");
        }
        if (statusCode == 401 || statusCode == 403) {
            return new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE, "La configuration Gemini est invalide ou indisponible.");
        }
        if (statusCode >= 400 && statusCode < 500) {
            return invalidResponse();
        }
        return new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE, "Le service Gemini est momentanément indisponible.");
    }
}
