package com.alergoassist.identity.infrastructure.adapter.out.directory;

import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.unboundid.ldap.listener.InMemoryDirectoryServer;
import com.unboundid.ldap.listener.InMemoryDirectoryServerConfig;
import com.unboundid.ldap.listener.InMemoryListenerConfig;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchEntry;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSearchRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryInterceptedSimpleBindRequest;
import com.unboundid.ldap.listener.interceptor.InMemoryOperationInterceptor;
import com.unboundid.ldap.sdk.Attribute;
import com.unboundid.ldap.sdk.Entry;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.Modification;
import com.unboundid.ldap.sdk.ModificationType;
import com.unboundid.ldap.sdk.OperationType;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SimpleBindRequest;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.KeyStore;
import java.time.Clock;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class LdapsDirectoryAuthenticationTests {
    private static final String BASE = "dc=example,dc=test";
    private static final String USERS = "ou=Users," + BASE;
    private static final String USER_DN = "cn=Test Doctor," + USERS;
    private static final String SERVICE_DN = "cn=Directory Reader," + BASE;
    private static final String SERVICE_UPN = "svc.identity@example.test";
    private static final String SERVICE_PASSWORD = "fictitious-reader-password";
    private static final String USER_PASSWORD = "fictitious-user-password";
    private static final String STORE_PASSWORD = "test-store-password";
    private static final UUID GUID = UUID.fromString("00112233-4455-6677-8899-aabbccddeeff");
    private static final byte[] GUID_BYTES = HexFormat.of().parseHex("33221100554477668899aabbccddeeff");
    @TempDir static Path certificates;
    private static Path trustedStore;
    private static Path untrustedStore;
    private static Path expiredStore;
    private static SSLContext serverTls;
    private static SSLContext wrongHostnameTls;
    private static SSLContext expiredTls;

    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final AtomicInteger userBinds = new AtomicInteger();
    private final AtomicInteger serviceBinds = new AtomicInteger();
    private InMemoryDirectoryServer server;
    private volatile boolean replaceGuid;
    private volatile boolean delaySearch;

    @BeforeAll
    static void generateTestCertificates() throws Exception {
        KeyStore serverKeys = generateTestKey("server", "localhost", "+0d");
        KeyStore wrongHostnameKeys = generateTestKey("other", "other.example.test", "+0d");
        KeyStore expiredKeys = generateTestKey("expired", "localhost", "-3d");
        serverTls = serverContext(serverKeys);
        wrongHostnameTls = serverContext(wrongHostnameKeys);
        expiredTls = serverContext(expiredKeys);
        trustedStore = trustOnly(serverKeys, "trusted");
        untrustedStore = trustOnly(wrongHostnameKeys, "other-trust");
        expiredStore = trustOnly(expiredKeys, "expired-trust");
    }

    @BeforeEach
    void startDirectory() throws Exception {
        startDirectory(serverTls);
    }

    private void startDirectory(SSLContext tls) throws Exception {
        var config = new InMemoryDirectoryServerConfig(BASE);
        config.setSchema(null);
        config.setAuthenticationRequiredOperationTypes(OperationType.SEARCH);
        config.setListenerConfigs(InMemoryListenerConfig.createLDAPSConfig("ldaps",
                InetAddress.getByName("127.0.0.1"), 0, tls.getServerSocketFactory(), null));
        config.addAdditionalBindCredentials(SERVICE_DN, SERVICE_PASSWORD);
        config.addInMemoryOperationInterceptor(new InMemoryOperationInterceptor() {
            @Override
            public void processSimpleBindRequest(InMemoryInterceptedSimpleBindRequest operation) throws LDAPException {
                var request = operation.getRequest();
                if (SERVICE_UPN.equals(request.getBindDN())) {
                    serviceBinds.incrementAndGet();
                    operation.setRequest(new SimpleBindRequest(SERVICE_DN, request.getPassword().getValue()));
                } else if (("{" + GUID + "}").equals(request.getBindDN())) {
                    userBinds.incrementAndGet();
                    operation.setRequest(new SimpleBindRequest(USER_DN, request.getPassword().getValue()));
                } else {
                    throw new LDAPException(ResultCode.INVALID_CREDENTIALS);
                }
            }

            @Override
            public void processSearchRequest(InMemoryInterceptedSearchRequest operation) {
                if (delaySearch) {
                    java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(750));
                }
            }

            @Override
            public void processSearchEntry(InMemoryInterceptedSearchEntry operation) {
                if (replaceGuid) {
                    Entry entry = operation.getSearchEntry().duplicate();
                    entry.setAttribute(new Attribute("objectGUID", new byte[16]));
                    operation.setSearchEntry(entry);
                }
            }
        });
        server = new InMemoryDirectoryServer(config);
        server.add("dn: " + BASE, "objectClass: domain", "dc: example");
        server.add("dn: " + USERS, "objectClass: organizationalUnit", "ou: Users");
        server.add(new Entry(USER_DN, new Attribute("objectClass", "person", "user"),
                new Attribute("objectCategory", "person"), new Attribute("sAMAccountName", "ad.doctor"),
                new Attribute("userPrincipalName", "ad.doctor@example.test"), new Attribute("objectGUID", GUID_BYTES),
                new Attribute("userAccountControl", "512"), new Attribute("accountExpires", "0"),
                new Attribute("userPassword", USER_PASSWORD)));
        server.startListening();
    }

    @AfterEach
    void closeDirectory() {
        if (server != null) {
            server.shutDown(true);
        }
        meters.close();
    }

    @Test
    void searchesByBothDirectoryNamesAndBindsByImmutableBinaryGuid() {
        var adapter = adapter("localhost", trustedStore, 2000);

        assertThat(adapter.findActiveIdentity("ad.doctor")).contains(GUID);
        assertThat(adapter.findActiveIdentity("ad.doctor@example.test")).contains(GUID);
        assertThat(adapter.authenticate(GUID.toString(), USER_PASSWORD)).isTrue();
        assertThat(adapter.authenticate(GUID.toString(), "incorrect")).isFalse();
        assertThat(adapter.authenticate(GUID.toString(), "")).isFalse();
        assertThat(adapter.isActive(GUID.toString())).isTrue();
        assertThat(userBinds).hasValue(2);
        assertThat(serviceBinds).hasValue(5);
        assertThat(meters.get("identity.directory.operation").tags("operation", "login", "outcome", "success")
                .timer().count()).isEqualTo(1);
    }

    @Test
    void rejectsWildcardAndFilterMetacharactersAsLiteralInput() {
        var adapter = adapter("localhost", trustedStore, 2000);

        assertThat(adapter.findActiveIdentity("*")).isEmpty();
        assertThat(adapter.findActiveIdentity("*)(objectClass=*)")).isEmpty();
        assertThat(userBinds).hasValue(0);
    }

    @Test
    void rejectsIdentityMismatchBeforeSendingUserCredentials() {
        var adapter = adapter("localhost", trustedStore, 2000);
        replaceGuid = true;

        assertThat(adapter.authenticate(GUID.toString(), USER_PASSWORD)).isFalse();
        assertThat(adapter.isActive(GUID.toString())).isFalse();
        assertThat(userBinds).hasValue(0);
    }

    @Test
    void rejectsDisabledAndExpiredAccountsWithoutUserBind() throws Exception {
        var adapter = adapter("localhost", trustedStore, 2000);
        server.modify(USER_DN, new Modification(ModificationType.REPLACE, "userAccountControl", "514"));
        assertThat(adapter.authenticate(GUID.toString(), USER_PASSWORD)).isFalse();
        assertThat(adapter.isActive(GUID.toString())).isFalse();
        server.modify(USER_DN, new Modification(ModificationType.REPLACE, "userAccountControl", "512"),
                new Modification(ModificationType.REPLACE, "accountExpires", "1"));
        assertThat(adapter.isActive(GUID.toString())).isFalse();
        assertThat(adapter.findActiveIdentity("ad.doctor")).isEmpty();
        assertThat(userBinds).hasValue(0);
    }

    @Test
    void missingAccountStateCannotBeTreatedAsActive() throws Exception {
        var adapter = adapter("localhost", trustedStore, 2000);
        server.modify(USER_DN, new Modification(ModificationType.DELETE, "accountExpires"));

        assertUnavailable(adapter);
        assertThat(userBinds).hasValue(0);
    }

    @Test
    void rejectsUntrustedCertificateAndTrustedCertificateForWrongHostBeforeBinding() throws Exception {
        assertUnavailable(adapter("localhost", untrustedStore, 2000));
        server.shutDown(true);
        startDirectory(wrongHostnameTls);
        assertUnavailable(adapter("localhost", untrustedStore, 2000));
        assertThat(serviceBinds).hasValue(0);
        assertThat(meters.get("identity.directory.operation").tags("operation", "login", "outcome", "tls_error")
                .timer().count()).isEqualTo(2);
    }

    @Test
    void rejectsAnExpiredPinnedCertificateBeforeBinding() throws Exception {
        server.shutDown(true);
        startDirectory(expiredTls);

        assertUnavailable(adapter("localhost", expiredStore, 2000));
        assertThat(serviceBinds).hasValue(0);
        assertThat(meters.get("identity.directory.operation").tags("operation", "login", "outcome", "tls_error")
                .timer().count()).isEqualTo(1);
    }

    @Test
    void closedListenerAndReadTimeoutFailClosedWithOperationalMetrics() {
        var stoppedAdapter = adapter("localhost", trustedStore, 2000);
        delaySearch = true;
        assertUnavailable(adapter("localhost", trustedStore, 150));
        server.shutDown(true);
        assertUnavailable(stoppedAdapter);
        assertThat(userBinds).hasValue(0);
        for (String outcome : new String[] {"timeout", "unavailable"}) {
            assertThat(meters.get("identity.directory.operation").tags("operation", "login", "outcome", outcome)
                    .timer().count()).isEqualTo(1);
        }
    }

    @Test
    void enabledConfigurationCanLoadPasswordsFromFiles() throws Exception {
        Path readerPassword = Files.writeString(certificates.resolve("reader.txt"), SERVICE_PASSWORD + "\r\n");
        Path storePassword = Files.writeString(certificates.resolve("trust.txt"), STORE_PASSWORD + "\n");
        new ApplicationContextRunner().withUserConfiguration(ActiveDirectoryConfiguration.class)
                .withBean(SimpleMeterRegistry.class, () -> meters).withBean(Clock.class, Clock::systemUTC)
                .withPropertyValues("identity.active-directory.enabled=true",
                        "identity.active-directory.url=ldaps://localhost:" + server.getListenPort(),
                        "identity.active-directory.base-dn=" + BASE,
                        "identity.active-directory.user-search-base=" + USERS,
                        "identity.active-directory.service-principal=" + SERVICE_UPN,
                        "identity.active-directory.service-password-file=" + readerPassword,
                        "identity.active-directory.trust-store-password-file=" + storePassword,
                        "identity.active-directory.trust-store-path=" + trustedStore,
                        "identity.active-directory.trust-store-type=PKCS12",
                        "identity.active-directory.connect-timeout-ms=2000",
                        "identity.active-directory.read-timeout-ms=2000")
                .run(context -> assertThat(context.getBean(DirectoryAuthentication.class)
                        .authenticate(GUID.toString(), USER_PASSWORD)).isTrue());
    }

    @Test
    void disabledConfigurationDoesNotLoadSecretsOrCreateAnAdapter() {
        new ApplicationContextRunner().withUserConfiguration(ActiveDirectoryConfiguration.class)
                .withPropertyValues("identity.active-directory.service-password-file=missing-file")
                .run(context -> assertThat(context).hasNotFailed().doesNotHaveBean(DirectoryAuthentication.class));
    }

    @Test
    void rejectsPlaintextConfiguration() {
        assertThatThrownBy(() -> new ActiveDirectoryConfiguration().activeDirectory(
                settings("ldap://localhost:389", trustedStore, 2000), meters, Clock.systemUTC()))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("ldaps://");
    }

    @Test
    void numericLoopbackCannotBypassHostnameVerification() {
        assertThatThrownBy(() -> adapter("127.0.0.1", trustedStore, 2000))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("DNS hostname");
    }

    private void assertUnavailable(DirectoryAuthentication adapter) {
        assertThatThrownBy(() -> adapter.authenticate(GUID.toString(), USER_PASSWORD))
                .isInstanceOf(DirectoryAuthentication.Unavailable.class).hasNoCause();
    }

    private DirectoryAuthentication adapter(String host, Path store, int readTimeout) {
        return new ActiveDirectoryConfiguration().activeDirectory(
                settings("ldaps://" + host + ":" + server.getListenPort(), store, readTimeout), meters, Clock.systemUTC());
    }

    private ActiveDirectorySettings settings(String url, Path store, int readTimeout) {
        return new ActiveDirectorySettings(url, BASE, USERS, SERVICE_UPN, SERVICE_PASSWORD, null, store.toString(),
                STORE_PASSWORD, null, "PKCS12", 2000, readTimeout);
    }

    private static SSLContext serverContext(KeyStore store) throws Exception {
        KeyManagerFactory keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(store, STORE_PASSWORD.toCharArray());
        SSLContext context = SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(), null, null);
        return context;
    }

    private static KeyStore generateTestKey(String name, String hostname, String startDate) throws Exception {
        Path path = certificates.resolve(name + ".p12");
        Path keytool = Path.of(System.getProperty("java.home"), "bin", "keytool");
        var process = new ProcessBuilder(keytool.toString(), "-genkeypair", "-alias", "ldaps", "-keyalg", "RSA",
                "-keysize", "2048", "-dname", "CN=" + hostname, "-ext", "SAN=dns:" + hostname,
                "-startdate", startDate, "-validity", "2",
                "-storetype", "PKCS12", "-keystore", path.toString(), "-storepass", STORE_PASSWORD,
                "-noprompt").redirectErrorStream(true).start();
        assertThat(process.waitFor(20, TimeUnit.SECONDS)).isTrue();
        assertThat(process.exitValue()).isZero();
        KeyStore store = KeyStore.getInstance("PKCS12");
        try (var input = Files.newInputStream(path)) {
            store.load(input, STORE_PASSWORD.toCharArray());
        }
        return store;
    }

    private static Path trustOnly(KeyStore source, String name) throws Exception {
        KeyStore store = KeyStore.getInstance("PKCS12");
        store.load(null);
        store.setCertificateEntry("ldaps", source.getCertificate("ldaps"));
        Path path = certificates.resolve(name + ".p12");
        try (var output = Files.newOutputStream(path)) {
            store.store(output, STORE_PASSWORD.toCharArray());
        }
        return path;
    }
}
