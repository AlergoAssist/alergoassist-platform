package com.alergoassist.identity.infrastructure.adapter.out.directory;

import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.unboundid.ldap.sdk.DN;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.OperationType;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.util.ssl.HostNameSSLSocketVerifier;
import com.unboundid.util.ssl.SSLSocketVerifier;
import io.micrometer.core.instrument.MeterRegistry;
import java.io.IOException;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyStore;
import java.security.cert.CertificateException;
import java.security.cert.X509Certificate;
import java.time.Clock;
import java.util.Arrays;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLPeerUnverifiedException;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;
import javax.net.ssl.TrustManagerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(prefix = "identity.active-directory", name = "enabled", havingValue = "true")
@EnableConfigurationProperties(ActiveDirectorySettings.class)
class ActiveDirectoryConfiguration {
    @Bean
    DirectoryAuthentication activeDirectory(ActiveDirectorySettings settings, MeterRegistry meters, Clock clock) {
        URI endpoint = endpoint(settings.url());
        String searchBase = searchBase(settings);
        if (blank(settings.servicePrincipal())) {
            throw new IllegalStateException("A directory service principal is required.");
        }
        var options = new LDAPConnectionOptions();
        options.setConnectTimeoutMillis(timeout(settings.connectTimeoutMs()));
        options.setResponseTimeoutMillis(timeout(settings.readTimeoutMs()));
        options.setResponseTimeoutMillis(OperationType.BIND, settings.readTimeoutMs());
        options.setResponseTimeoutMillis(OperationType.SEARCH, settings.readTimeoutMs());
        options.setFollowReferrals(false);
        options.setBindWithDNRequiresPassword(true);
        options.setSSLSocketVerifier(hostnameVerifier());

        return new LdapsDirectoryAuthentication(socketFactory(settings), options, endpoint.getHost(),
                endpoint.getPort() == -1 ? 636 : endpoint.getPort(), searchBase, settings.servicePrincipal(),
                secret(settings.servicePassword(), settings.servicePasswordFile(), "directory service"), meters, clock);
    }

    private static URI endpoint(String url) {
        URI uri;
        try {
            uri = URI.create(url == null ? "" : url);
        } catch (IllegalArgumentException exception) {
            throw new IllegalStateException("Invalid directory LDAPS URL.");
        }
        if (!"ldaps".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getHost().matches("[0-9.]+") || uri.getHost().contains(":")
                || uri.getUserInfo() != null || !uri.getPath().isEmpty() || uri.getQuery() != null
                || uri.getFragment() != null || uri.getPort() == 0 || uri.getPort() > 65535
                || uri.getRawAuthority().endsWith(":")) {
            throw new IllegalStateException("Directory URL must contain only ldaps://hostname[:port] with a DNS hostname.");
        }
        return uri;
    }

    private static SSLSocketVerifier hostnameVerifier() {
        var verifier = new HostNameSSLSocketVerifier(false, false);
        return new SSLSocketVerifier() {
            @Override
            public void verifySSLSocket(String host, int port, SSLSocket socket) throws LDAPException {
                try {
                    verifier.verifySSLSocket(host, port, socket);
                    // Check the leaf's validity even when the TrustStore pins it as a trust anchor.
                    ((X509Certificate) socket.getSession().getPeerCertificates()[0]).checkValidity();
                } catch (LDAPException | SSLPeerUnverifiedException | CertificateException exception) {
                    throw new LDAPException(ResultCode.CONNECT_ERROR,
                            new SSLPeerUnverifiedException("Directory TLS peer identity could not be verified."));
                }
            }
        };
    }

    private static String searchBase(ActiveDirectorySettings settings) {
        try {
            if (!blank(settings.baseDn()) && !blank(settings.userSearchBase())) {
                DN base = new DN(settings.baseDn());
                DN search = new DN(settings.userSearchBase());
                if (search.isDescendantOf(base, true)) {
                    return search.toString();
                }
            }
        } catch (LDAPException exception) {
            throw new IllegalStateException("Invalid directory base DN or user search base.");
        }
        throw new IllegalStateException("Directory user search base must be within the base DN.");
    }

    private static int timeout(int value) {
        if (value < 1 || value > 30000) {
            throw new IllegalStateException("Directory timeouts must be between 1 and 30000 milliseconds.");
        }
        return value;
    }

    private static SSLSocketFactory socketFactory(ActiveDirectorySettings settings) {
        if (blank(settings.trustStorePath()) || blank(settings.trustStoreType())) {
            throw new IllegalStateException("Directory TrustStore path and type are required.");
        }
        char[] password = secret(settings.trustStorePassword(), settings.trustStorePasswordFile(),
                "directory TrustStore").toCharArray();
        try (var input = Files.newInputStream(Path.of(settings.trustStorePath()))) {
            KeyStore store = KeyStore.getInstance(settings.trustStoreType());
            store.load(input, password);
            TrustManagerFactory trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
            trust.init(store);
            SSLContext context = SSLContext.getInstance("TLS");
            context.init(null, trust.getTrustManagers(), null);
            return context.getSocketFactory();
        } catch (IOException | GeneralSecurityException | IllegalArgumentException exception) {
            throw new IllegalStateException("Could not load the directory TrustStore.");
        } finally {
            Arrays.fill(password, '\0');
        }
    }

    private static String secret(String value, String file, String label) {
        if (blank(value) == blank(file)) {
            throw new IllegalStateException("Configure one password source for the " + label + ".");
        }
        if (!blank(file)) {
            try {
                value = Files.readString(Path.of(file)).replaceFirst("\\r?\\n\\z", "");
            } catch (IOException | IllegalArgumentException exception) {
                throw new IllegalStateException("Could not read the " + label + " password file.");
            }
        }
        if (blank(value)) {
            throw new IllegalStateException("The " + label + " password must be nonblank.");
        }
        return value;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}
