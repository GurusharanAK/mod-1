package com.org.dos.support.common.config;

import org.springframework.beans.factory.config.ConfigurableBeanFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.web.client.RestClientCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Scope;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

import java.net.http.HttpClient;
import java.time.Duration;

/**
 * Configures {@link RestClient.Builder} instances with bounded 5s connect and 15s read timeouts.
 * Uses prototype scope and a {@link RestClientCustomizer} so clients never share a mutable builder (C-5).
 * Traceability: NFR-07, P1 §3.4
 */
@Configuration
public class RestClientConfig {

    @Bean
    public RestClientCustomizer dosRestClientCustomizer() {
        return builder -> builder.requestFactory(createRequestFactory());
    }

    @Bean
    @Scope(ConfigurableBeanFactory.SCOPE_PROTOTYPE)
    @ConditionalOnMissingBean
    public RestClient.Builder restClientBuilder() {
        return RestClient.builder().requestFactory(createRequestFactory());
    }

    private JdkClientHttpRequestFactory createRequestFactory() {
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(5))
                .build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(Duration.ofSeconds(15));
        return requestFactory;
    }
}
