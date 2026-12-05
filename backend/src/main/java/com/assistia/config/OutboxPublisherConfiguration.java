package com.assistia.config;

import com.assistia.repository.OutboxEventClaimRepository;
import com.assistia.service.OutboxHmacSigner;
import com.assistia.service.OutboxProperties;
import com.assistia.service.OutboxPublisher;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

@Configuration
@EnableScheduling
@EnableConfigurationProperties(OutboxProperties.class)
@ConditionalOnProperty(prefix = "assistia.outbox", name = "enabled", havingValue = "true")
public class OutboxPublisherConfiguration {
    @Bean
    RestClient outboxRestClient(OutboxProperties properties) {
        properties.validate();
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(properties.getConnectTimeoutMs()))
                .followRedirects(HttpClient.Redirect.NEVER)
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofMillis(properties.getReadTimeoutMs()));
        return RestClient.builder().requestFactory(requestFactory).build();
    }

    @Bean
    OutboxHmacSigner outboxHmacSigner() {
        return new OutboxHmacSigner();
    }

    @Bean
    OutboxPublisher outboxPublisher(
            OutboxEventClaimRepository events,
            RestClient outboxRestClient,
            OutboxProperties properties,
            OutboxHmacSigner signer) {
        return new OutboxPublisher(events, outboxRestClient, properties, signer);
    }
}
