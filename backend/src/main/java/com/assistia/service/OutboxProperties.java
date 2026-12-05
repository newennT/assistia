package com.assistia.service;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.net.URI;
import java.nio.charset.StandardCharsets;

@ConfigurationProperties(prefix = "assistia.outbox")
public class OutboxProperties {
    private boolean enabled;
    private String webhookUrl = "";
    private String hmacSecret = "";
    private long pollIntervalMs = 1_000;
    private int batchSize = 10;
    private int maxAttempts = 10;
    private int reservationSeconds = 120;
    private int connectTimeoutMs = 2_000;
    private int readTimeoutMs = 5_000;

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public String getWebhookUrl() {
        return webhookUrl;
    }

    public void setWebhookUrl(String webhookUrl) {
        this.webhookUrl = webhookUrl;
    }

    public String getHmacSecret() {
        return hmacSecret;
    }

    public void setHmacSecret(String hmacSecret) {
        this.hmacSecret = hmacSecret;
    }

    public long getPollIntervalMs() {
        return pollIntervalMs;
    }

    public void setPollIntervalMs(long pollIntervalMs) {
        this.pollIntervalMs = pollIntervalMs;
    }

    public int getBatchSize() {
        return batchSize;
    }

    public void setBatchSize(int batchSize) {
        this.batchSize = batchSize;
    }

    public int getMaxAttempts() {
        return maxAttempts;
    }

    public void setMaxAttempts(int maxAttempts) {
        this.maxAttempts = maxAttempts;
    }

    public int getReservationSeconds() {
        return reservationSeconds;
    }

    public void setReservationSeconds(int reservationSeconds) {
        this.reservationSeconds = reservationSeconds;
    }

    public int getConnectTimeoutMs() {
        return connectTimeoutMs;
    }

    public void setConnectTimeoutMs(int connectTimeoutMs) {
        this.connectTimeoutMs = connectTimeoutMs;
    }

    public int getReadTimeoutMs() {
        return readTimeoutMs;
    }

    public void setReadTimeoutMs(int readTimeoutMs) {
        this.readTimeoutMs = readTimeoutMs;
    }

    public void validate() {
        if (webhookUrl == null || webhookUrl.isBlank()
                || hmacSecret == null
                || hmacSecret.getBytes(StandardCharsets.UTF_8).length < 32) {
            throw new IllegalStateException(
                    "Outbox publication requires a webhook URL and an HMAC secret of at least 32 UTF-8 bytes.");
        }
        URI uri;
        try {
            uri = URI.create(webhookUrl);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Outbox webhook URL is invalid.", exception);
        }
        if (!("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                || uri.getHost() == null
                || uri.getUserInfo() != null
                || uri.getFragment() != null) {
            throw new IllegalStateException("Outbox webhook URL must be an absolute HTTP or HTTPS URL.");
        }
        if (pollIntervalMs < 100 || batchSize < 1 || batchSize > 100
                || maxAttempts < 1 || reservationSeconds < 1
                || connectTimeoutMs < 1 || readTimeoutMs < 1
                || (long) connectTimeoutMs + readTimeoutMs >= (long) reservationSeconds * 1_000) {
            throw new IllegalStateException("Outbox publication timing and batch properties are invalid.");
        }
    }
}
