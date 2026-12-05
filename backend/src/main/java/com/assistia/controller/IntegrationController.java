package com.assistia.controller;

import com.assistia.dto.TicketAnalysisResponse;
import com.assistia.service.TicketAnalysisService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/integration")
public class IntegrationController {
    public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";

    private final TicketAnalysisService ticketAnalysisService;

    public IntegrationController(TicketAnalysisService ticketAnalysisService) {
        this.ticketAnalysisService = ticketAnalysisService;
    }

    @PostMapping("/tickets/{ticketId}/analyses")
    public TicketAnalysisResponse analyze(
            @PathVariable Long ticketId,
            @RequestHeader(IDEMPOTENCY_KEY_HEADER) String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                    "La clé d'idempotence est obligatoire.");
        }
        return ticketAnalysisService.analyzeForIntegration(ticketId, idempotencyKey);
    }

    @GetMapping("/tickets/{ticketId}/analyses/{analysisId}")
    public TicketAnalysisResponse getAnalysis(
            @PathVariable Long ticketId,
            @PathVariable Long analysisId) {
        return ticketAnalysisService.getIntegrationAnalysis(ticketId, analysisId);
    }
}
