package com.assistia.support;

import org.springframework.test.context.DynamicPropertyRegistry;

import java.util.Arrays;

public final class SqlServerTestDatabaseGuard {
    private SqlServerTestDatabaseGuard() {
    }

    public static void registerAssistIAV6Database(DynamicPropertyRegistry registry) {
        String configuredUrl = System.getenv("SPRING_DATASOURCE_URL");
        if (configuredUrl == null || configuredUrl.isBlank()) {
            configuredUrl = System.getenv("ASSISTIA_SQLSERVER_V6_TEST_URL");
        }
        if (configuredUrl == null || configuredUrl.isBlank()) {
            configuredUrl = "jdbc:sqlserver://localhost:1434;databaseName=AssistIAV6Test;"
                    + "encrypt=true;trustServerCertificate=true;vectorTypeSupport=v2";
        }
        String[] databaseParameters = Arrays.stream(configuredUrl.split(";"))
                .map(String::trim)
                .filter(parameter -> parameter.regionMatches(true, 0, "databaseName=", 0, 13)
                        || parameter.regionMatches(true, 0, "database=", 0, 9))
                .toArray(String[]::new);
        if (databaseParameters.length != 1) {
            throw invalidDatabase();
        }
        int separator = databaseParameters[0].indexOf('=');
        if (!databaseParameters[0].substring(separator + 1).trim().equalsIgnoreCase("AssistIAV6Test")) {
            throw invalidDatabase();
        }
        String safeUrl = configuredUrl;
        registry.add("spring.datasource.url", () -> safeUrl);
    }

    private static IllegalStateException invalidDatabase() {
        return new IllegalStateException(
                "SQL Server integration tests may only target the AssistIAV6Test database.");
    }
}
