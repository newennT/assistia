package com.assistia.service;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class OutboxPropertiesTest {
    @Test
    void publicationIsDisabledByDefaultSoStartupDoesNotRequireN8n() {
        OutboxProperties properties = new OutboxProperties();

        assertThat(properties.isEnabled()).isFalse();
    }

    @Test
    void requiresAnAbsoluteWebhookUrlAndStrongHmacSecretWhenEnabled() {
        OutboxProperties properties = new OutboxProperties();

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("webhook URL");

        properties.setWebhookUrl("http://n8n:5678/webhook/assistia");
        properties.setHmacSecret("0123456789abcdef0123456789abcdef");
        properties.validate();
    }

    @Test
    void rejectsReservationsShorterThanConfiguredHttpTimeouts() {
        OutboxProperties properties = new OutboxProperties();
        properties.setWebhookUrl("http://n8n:5678/webhook/assistia");
        properties.setHmacSecret("0123456789abcdef0123456789abcdef");
        properties.setReservationSeconds(5);

        assertThatThrownBy(properties::validate)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("timing");
    }
}
