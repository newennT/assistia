package com.assistia.config;

import com.assistia.service.GeminiAnalysisProvider;
import com.assistia.service.EmbeddingProvider;
import com.assistia.service.DiagnosticGenerationProvider;
import com.assistia.service.DiagnosticToolExecutor;
import com.assistia.service.GeminiEmbeddingProvider;
import com.assistia.service.GeminiKnowledgeRagGenerationProvider;
import com.assistia.service.GeminiStructuredOutputProvider;
import com.assistia.service.GeminiDiagnosticGenerationProvider;
import com.assistia.service.KnowledgeRagGenerationProvider;
import com.assistia.service.TicketDiagnosticTools;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.google.genai.Client;
import com.google.genai.types.HttpOptions;
import jakarta.validation.Validator;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Conditional;
import org.springframework.context.annotation.Configuration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.core.env.Environment;

@Configuration
public class GeminiConfiguration {

    @Bean(destroyMethod = "close")
    @Conditional(GeminiApiKeyCondition.class)
    Client geminiClient(Environment environment, @Value("${assistia.gemini.timeout-ms:30000}") int timeoutMillis) {
        return Client.builder()
                .apiKey(environment.getProperty("GEMINI_API_KEY"))
                .httpOptions(HttpOptions.builder().apiVersion("v1beta").timeout(timeoutMillis).build())
                .build();
    }

    @Bean(destroyMethod = "close")
    @Conditional(GeminiApiKeyCondition.class)
    Client diagnosticGeminiClient(
            Environment environment,
            @Value("${assistia.diagnostic.gemini-timeout-ms:20000}") int timeoutMillis) {
        return Client.builder()
                .apiKey(environment.getProperty("GEMINI_API_KEY"))
                .httpOptions(HttpOptions.builder().apiVersion("v1beta").timeout(timeoutMillis).build())
                .build();
    }

    @Bean
    @Conditional(GeminiApiKeyCondition.class)
    GeminiAnalysisProvider geminiAnalysisProvider(
            @Qualifier("geminiClient") Client geminiClient,
            ObjectMapper objectMapper,
            TicketDiagnosticTools diagnosticTools,
            @Value("${assistia.gemini.model:gemini-3.6-flash}") String model) {
        return new GeminiStructuredOutputProvider(geminiClient.models, objectMapper, model, diagnosticTools);
    }

    @Bean
    @Conditional(GeminiApiKeyCondition.class)
    DiagnosticGenerationProvider geminiDiagnosticGenerationProvider(
            @Qualifier("diagnosticGeminiClient") Client diagnosticGeminiClient,
            ObjectMapper objectMapper,
            Validator validator,
            DiagnosticToolExecutor diagnosticToolExecutor,
            @Value("${assistia.gemini.model:gemini-3.6-flash}") String model,
            @Value("${assistia.diagnostic.max-tool-calls:3}") int maxToolCalls,
            @Value("${assistia.diagnostic.max-tool-turns:2}") int maxToolTurns,
            @Value("${assistia.diagnostic.max-tool-result-characters:24000}") int maxToolResultCharacters,
            @Value("${assistia.diagnostic.gemini-timeout-ms:20000}") int geminiRequestTimeoutMillis) {
        return new GeminiDiagnosticGenerationProvider(
                diagnosticGeminiClient.models,
                objectMapper,
                validator,
                diagnosticToolExecutor,
                model,
                maxToolCalls,
                maxToolTurns,
                maxToolResultCharacters,
                geminiRequestTimeoutMillis);
    }

    @Bean
    @Conditional(GeminiApiKeyCondition.class)
    @ConditionalOnProperty(name = "assistia.rag.enabled", havingValue = "true")
    EmbeddingProvider geminiEmbeddingProvider(
            @Qualifier("geminiClient") Client geminiClient,
            @Value("${assistia.embedding.model:gemini-embedding-2}") String model,
            @Value("${assistia.embedding.output-dimensions:1536}") int outputDimensions) {
        return new GeminiEmbeddingProvider(geminiClient.models, model, outputDimensions);
    }

    @Bean
    @Conditional(GeminiApiKeyCondition.class)
    @ConditionalOnProperty(name = "assistia.rag.enabled", havingValue = "true")
    KnowledgeRagGenerationProvider geminiKnowledgeRagGenerationProvider(
            @Qualifier("geminiClient") Client geminiClient,
            ObjectMapper objectMapper,
            @Value("${assistia.gemini.model:gemini-3.6-flash}") String model) {
        return new GeminiKnowledgeRagGenerationProvider(geminiClient.models, objectMapper, model);
    }
}
