package com.assistia.controller;

import com.assistia.dto.diagnostic.DiagnosticRequest;
import com.assistia.dto.diagnostic.DiagnosticResponse;
import com.assistia.security.AssistiaPrincipal;
import com.assistia.service.DiagnosticOrchestrationService;
import jakarta.validation.Valid;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/diagnostics")
public class DiagnosticController {
    private final DiagnosticOrchestrationService diagnosticService;

    public DiagnosticController(DiagnosticOrchestrationService diagnosticService) {
        this.diagnosticService = diagnosticService;
    }

    @PostMapping
    public DiagnosticResponse diagnose(
            @Valid @RequestBody DiagnosticRequest request,
            Authentication authentication) {
        AssistiaPrincipal principal = (AssistiaPrincipal) authentication.getPrincipal();
        return diagnosticService.diagnose(
                request.ticketId(), request.question(), principal.id(), principal.role());
    }
}
