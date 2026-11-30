package com.alergoassist.patient.infrastructure.config;

import java.net.URI;
import java.util.Locale;
import java.util.Set;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.util.Timeout;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.scheduling.annotation.EnableScheduling;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@EnableConfigurationProperties({PatientIntegrationConfiguration.Identity.class, PatientIntegrationConfiguration.Outbox.class})
public class PatientIntegrationConfiguration {

    private static final Set<String> LOOPBACK = Set.of("localhost", "127.0.0.1", "[::1]");

    @ConfigurationProperties("patient.identity")
    public record Identity(String baseUrl, boolean allowLocalHttp, int connectTimeoutMs, int readTimeoutMs) {
    }

    @ConfigurationProperties("patient.outbox")
    public record Outbox(boolean enabled, long pollIntervalMs, int maxAttempts, String webhookUrl, String webhookSecret,
            boolean allowLocalHttp) {
    }

    @Bean
    CloseableHttpClient identityHttpClient(Identity settings) {
        return httpClient(settings.connectTimeoutMs(), settings.readTimeoutMs(), 20, false);
    }

    @Bean
    HttpComponentsClientHttpRequestFactory webhookHttpRequests() {
        return new HttpComponentsClientHttpRequestFactory(httpClient(1000, 2000, 2, true));
    }

    public static URI trustedUri(String raw, boolean allowLocalHttp, String localContainer, String configuration) {
        if (raw != null && !raw.isBlank()) {
            URI uri;
            try {
                uri = URI.create(raw);
            } catch (IllegalArgumentException ignored) {
                throw invalidUrl(configuration);
            }
            if (uri.getHost() != null && uri.getUserInfo() == null && uri.getFragment() == null
                    && uri.getQuery() == null && (uri.getPort() == -1 || (uri.getPort() > 0 && uri.getPort() <= 65535))) {
                String host = uri.getHost().toLowerCase(Locale.ROOT);
                boolean localHost = LOOPBACK.contains(host) || localContainer.equals(host);
                if ("https".equalsIgnoreCase(uri.getScheme())
                        || ("http".equalsIgnoreCase(uri.getScheme()) && allowLocalHttp && localHost)) {
                    return uri;
                }
            }
        }
        throw invalidUrl(configuration);
    }

    private static IllegalArgumentException invalidUrl(String configuration) {
        return new IllegalArgumentException(configuration + " requires a trusted HTTPS URL or an explicitly allowed local HTTP endpoint.");
    }

    private static CloseableHttpClient httpClient(int connectMs, int readMs, int poolSize, boolean statusOnly) {
        if (connectMs < 1 || readMs < 1 || connectMs > 30_000 || readMs > 30_000) {
            throw new IllegalArgumentException("Patient HTTP timeouts must be between 1 and 30000 ms.");
        }
        Timeout connect = Timeout.ofMilliseconds(connectMs);
        Timeout read = Timeout.ofMilliseconds(readMs);
        var manager = PoolingHttpClientConnectionManagerBuilder.create().setMaxConnTotal(poolSize)
                .setMaxConnPerRoute(poolSize).setDefaultConnectionConfig(ConnectionConfig.custom()
                        .setConnectTimeout(connect).setSocketTimeout(read).build()).build();
        var config = RequestConfig.custom().setConnectionRequestTimeout(connect).setResponseTimeout(read)
                .setAuthenticationEnabled(false).build();
        var builder = HttpClients.custom().setConnectionManager(manager).setDefaultRequestConfig(config)
                .disableAutomaticRetries().disableRedirectHandling().disableCookieManagement()
                .disableContentCompression();
        if (statusOnly) {
            // Closing the connection avoids draining arbitrary webhook response bodies for pool reuse.
            builder.setConnectionReuseStrategy((request, response, context) -> false)
                    .addResponseInterceptorLast((response, details, context) -> {
                        if (response instanceof ClassicHttpResponse classic) {
                            classic.setEntity(null);
                        }
                    });
        }
        return builder.build();
    }
}
