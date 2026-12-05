package com.assistia.security;

import com.assistia.dto.ApiErrorResponse;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.List;

@Component
public class N8nIntegrationAuthenticationFilter extends OncePerRequestFilter {
    public static final String API_KEY_HEADER = "X-AssistIA-Integration-Key";

    private final ObjectMapper objectMapper;
    private final String configuredApiKey;

    public N8nIntegrationAuthenticationFilter(
            ObjectMapper objectMapper,
            @Value("${assistia.integration.api-key:}") String configuredApiKey) {
        this.objectMapper = objectMapper;
        this.configuredApiKey = configuredApiKey == null ? "" : configuredApiKey.trim();
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {
        String suppliedApiKey = request.getHeader(API_KEY_HEADER);
        boolean integrationRoute = request.getRequestURI().startsWith("/api/integration/");

        if (suppliedApiKey != null) {
            if (!validKey(suppliedApiKey)) {
                writeError(response, HttpStatus.UNAUTHORIZED,
                        "Authentification technique invalide.", request);
                return;
            }
            if (!integrationRoute) {
                writeError(response, HttpStatus.FORBIDDEN,
                        "Accès refusé.", request);
                return;
            }
            IntegrationPrincipal principal = new IntegrationPrincipal("n8n-integration");
            UsernamePasswordAuthenticationToken authentication =
                    UsernamePasswordAuthenticationToken.authenticated(
                            principal,
                            null,
                            List.of(new SimpleGrantedAuthority("ROLE_INTEGRATION")));
            SecurityContextHolder.getContext().setAuthentication(authentication);
        } else if (integrationRoute) {
            writeError(response, HttpStatus.UNAUTHORIZED,
                    "Authentification technique requise.", request);
            return;
        }

        filterChain.doFilter(request, response);
    }

    private boolean validKey(String suppliedApiKey) {
        if (configuredApiKey.isEmpty()) {
            return false;
        }
        return MessageDigest.isEqual(
                suppliedApiKey.getBytes(StandardCharsets.UTF_8),
                configuredApiKey.getBytes(StandardCharsets.UTF_8));
    }

    private void writeError(
            HttpServletResponse response,
            HttpStatus status,
            String message,
            HttpServletRequest request) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        objectMapper.writeValue(response.getOutputStream(),
                new ApiErrorResponse(status.value(), status.getReasonPhrase(), message,
                        request.getRequestURI()));
    }
}
