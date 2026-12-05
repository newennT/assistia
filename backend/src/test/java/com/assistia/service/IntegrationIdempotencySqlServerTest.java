package com.assistia.service;

import com.assistia.entity.AIAnalysis;
import com.assistia.entity.Ticket;
import com.assistia.entity.TicketCategory;
import com.assistia.entity.TicketPriority;
import com.assistia.entity.TicketStatus;
import com.assistia.entity.User;
import com.assistia.entity.UserRole;
import com.assistia.dto.TicketAnalysisResponse;
import com.assistia.repository.AIAnalysisRepository;
import com.assistia.repository.TicketRepository;
import com.assistia.repository.UserRepository;
import com.assistia.support.SqlServerTestDatabaseGuard;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.jdbc.AutoConfigureTestDatabase;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.nullable;
import static org.mockito.Mockito.when;

/** Opt-in test for SQL Server application-lock semantics; never targets a developer database. */
@SpringBootTest(properties = "assistia.integration.api-key=sqlserver-test-key")
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@ActiveProfiles("sqlserver-v6")
@EnabledIfEnvironmentVariable(named = "ASSISTIA_SQLSERVER_V6_TESTS", matches = "true")
class IntegrationIdempotencySqlServerTest {
    @Autowired
    private TicketAnalysisService ticketAnalysisService;

    @Autowired
    private AIAnalysisRepository analysisRepository;

    @Autowired
    private TicketRepository ticketRepository;

    @Autowired
    private UserRepository userRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @MockitoBean
    private GeminiAnalysisProvider geminiAnalysisProvider;

    private Long ticketId;
    private Long secondTicketId;

    @DynamicPropertySource
    static void protectTestDatabase(DynamicPropertyRegistry registry) {
        SqlServerTestDatabaseGuard.registerAssistIAV6Database(registry);
    }

    @BeforeEach
    void setUp() {
        analysisRepository.deleteAllInBatch();
        ticketRepository.deleteAllInBatch();
        userRepository.deleteAllInBatch();
        User creator = userRepository.saveAndFlush(new User(
                "idempotency-" + UUID.randomUUID() + "@assistia.local",
                "Integration",
                "Test",
                UserRole.USER,
                "IT"));
        ticketId = createTicket(creator, "Ticket one").getId();
        secondTicketId = createTicket(creator, "Ticket two").getId();
    }

    @Test
    void concurrentSameKeyMakesOneProviderCallAndRetryReturnsPersistedAnalysis() throws Exception {
        CountDownLatch providerStarted = new CountDownLatch(1);
        CountDownLatch releaseProvider = new CountDownLatch(1);
        AtomicInteger providerCalls = new AtomicInteger();
        when(geminiAnalysisProvider.generate(any(), nullable(Long.class), nullable(UserRole.class)))
                .thenAnswer(invocation -> {
                    providerCalls.incrementAndGet();
                    providerStarted.countDown();
                    await(releaseProvider);
                    return validAnalysisJson();
                });

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<TicketAnalysisResponse> first = executor.submit(
                    () -> ticketAnalysisService.analyzeForIntegration(ticketId, "same-key"));
            assertThat(providerStarted.await(10, TimeUnit.SECONDS)).isTrue();

            Future<Throwable> second = executor.submit(() -> captureFailure(
                    () -> ticketAnalysisService.analyzeForIntegration(ticketId, "same-key")));
            Throwable secondFailure = second.get(5, TimeUnit.SECONDS);
            assertThat(secondFailure).isInstanceOf(SqlServerApplicationLockException.class);
            assertThat(((SqlServerApplicationLockException) secondFailure).returnCode()).isEqualTo(-1);

            releaseProvider.countDown();
            TicketAnalysisResponse firstResponse = first.get(20, TimeUnit.SECONDS);
            assertThat(ticketAnalysisService.analyzeForIntegration(ticketId, "same-key").id())
                    .isEqualTo(firstResponse.id());
        } finally {
            releaseProvider.countDown();
        }

        assertThat(providerCalls).hasValue(1);
        assertThat(analysisRepository.findAllByTicket_IdOrderByCreatedAtDesc(ticketId))
                .extracting(AIAnalysis::getId)
                .containsExactly(analysisRepository.findByTicket_IdAndIntegrationIdempotencyKey(
                        ticketId, "same-key").orElseThrow().getId());
    }

    @Test
    void providerFailureReleasesLockAndAllowsRetry() {
        AtomicInteger providerCalls = new AtomicInteger();
        when(geminiAnalysisProvider.generate(any(), nullable(Long.class), nullable(UserRole.class)))
                .thenAnswer(invocation -> {
                    if (providerCalls.incrementAndGet() == 1) {
                        throw new GeminiProviderException(504);
                    }
                    return validAnalysisJson();
                });

        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> ticketAnalysisService.analyzeForIntegration(ticketId, "retry-after-error"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);

        TicketAnalysisResponse retry =
                ticketAnalysisService.analyzeForIntegration(ticketId, "retry-after-error");

        assertThat(retry.id()).isNotNull();
        assertThat(providerCalls).hasValue(2);
        assertThat(analysisRepository.findByTicket_IdAndIntegrationIdempotencyKey(
                ticketId, "retry-after-error")).isPresent();
    }

    @Test
    void persistenceFailureReleasesLockAndAllowsRetry() {
        String triggerName = "trg_idempotency_test_" + UUID.randomUUID().toString().replace("-", "");
        jdbc.execute("""
                CREATE TRIGGER dbo.%s ON dbo.ai_analyses
                AFTER INSERT AS
                BEGIN
                    IF EXISTS (SELECT 1 FROM inserted WHERE ticket_id = %d)
                    BEGIN
                        THROW 51000, 'Intentional integration test failure.', 1;
                    END
                END
                """.formatted(triggerName, ticketId));
        AtomicInteger providerCalls = new AtomicInteger();
        when(geminiAnalysisProvider.generate(any(), nullable(Long.class), nullable(UserRole.class)))
                .thenAnswer(invocation -> {
                    providerCalls.incrementAndGet();
                    return validAnalysisJson();
                });

        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(
                            () -> ticketAnalysisService.analyzeForIntegration(ticketId, "retry-after-persist-error"))
                    .isInstanceOf(org.springframework.web.server.ResponseStatusException.class);
        } finally {
            jdbc.execute("DROP TRIGGER dbo." + triggerName);
        }

        TicketAnalysisResponse retry =
                ticketAnalysisService.analyzeForIntegration(ticketId, "retry-after-persist-error");

        assertThat(retry.id()).isNotNull();
        assertThat(providerCalls).hasValue(2);
        assertThat(analysisRepository.findByTicket_IdAndIntegrationIdempotencyKey(
                ticketId, "retry-after-persist-error")).isPresent();
    }

    @Test
    void differentKeysForOneTicketDoNotBlockEachOther() throws Exception {
        assertIndependentCallsRunConcurrently(ticketId, "key-one", ticketId, "key-two");
    }

    @Test
    void sameKeyForDifferentTicketsDoesNotBlockEitherCall() throws Exception {
        assertIndependentCallsRunConcurrently(ticketId, "shared-key", secondTicketId, "shared-key");
    }

    private void assertIndependentCallsRunConcurrently(
            Long firstTicketId,
            String firstKey,
            Long secondTicketId,
            String secondKey) throws Exception {
        CountDownLatch bothProvidersStarted = new CountDownLatch(2);
        CountDownLatch releaseProviders = new CountDownLatch(1);
        AtomicInteger providerCalls = new AtomicInteger();
        when(geminiAnalysisProvider.generate(any(), nullable(Long.class), nullable(UserRole.class)))
                .thenAnswer(invocation -> {
                    providerCalls.incrementAndGet();
                    bothProvidersStarted.countDown();
                    await(releaseProviders);
                    return validAnalysisJson();
                });

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<TicketAnalysisResponse> first = executor.submit(
                    () -> ticketAnalysisService.analyzeForIntegration(firstTicketId, firstKey));
            Future<TicketAnalysisResponse> second = executor.submit(
                    () -> ticketAnalysisService.analyzeForIntegration(secondTicketId, secondKey));
            assertThat(bothProvidersStarted.await(10, TimeUnit.SECONDS)).isTrue();
            releaseProviders.countDown();
            assertThat(first.get(20, TimeUnit.SECONDS).id()).isNotNull();
            assertThat(second.get(20, TimeUnit.SECONDS).id()).isNotNull();
        } finally {
            releaseProviders.countDown();
        }
        assertThat(providerCalls).hasValue(2);
    }

    private Ticket createTicket(User creator, String title) {
        return ticketRepository.saveAndFlush(new Ticket(
                title,
                "La connexion VPN échoue.",
                TicketStatus.OPEN,
                TicketPriority.MEDIUM,
                TicketCategory.VPN,
                creator,
                null));
    }

    private Throwable captureFailure(Runnable operation) {
        try {
            operation.run();
            return null;
        } catch (RuntimeException exception) {
            return exception;
        }
    }

    private void await(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(15, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out waiting for the SQL Server idempotency test.");
        }
    }

    private String validAnalysisJson() {
        return """
                {
                  "summary":"La connexion VPN échoue.",
                  "suggestedCategory":"VPN",
                  "suggestedPriority":"HIGH",
                  "possibleCauses":["Le profil VPN est à vérifier."],
                  "suggestedActions":["Relever le code d'erreur."],
                  "confidence":0.75
                }
                """;
    }
}
