package com.alergoassist.identity.infrastructure.adapter.out.directory;

import com.alergoassist.identity.application.port.out.DirectoryAuthentication;
import com.unboundid.ldap.sdk.Filter;
import com.unboundid.ldap.sdk.LDAPConnection;
import com.unboundid.ldap.sdk.LDAPConnectionOptions;
import com.unboundid.ldap.sdk.LDAPException;
import com.unboundid.ldap.sdk.LDAPSearchException;
import com.unboundid.ldap.sdk.ResultCode;
import com.unboundid.ldap.sdk.SearchRequest;
import com.unboundid.ldap.sdk.SearchResult;
import com.unboundid.ldap.sdk.SearchResultEntry;
import com.unboundid.ldap.sdk.SearchScope;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.net.SocketTimeoutException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.security.cert.CertificateException;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocketFactory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

final class LdapsDirectoryAuthentication implements DirectoryAuthentication {
    private static final Logger LOG = LoggerFactory.getLogger(LdapsDirectoryAuthentication.class);
    private static final String GUID = "objectGUID";
    private static final String ACCOUNT_CONTROL = "userAccountControl";
    private static final String ACCOUNT_EXPIRES = "accountExpires";
    private static final int ACCOUNT_DISABLED = 0x0002;
    private static final long WINDOWS_EPOCH_OFFSET_MILLIS = 11_644_473_600_000L;
    private static final Filter PERSON = Filter.createANDFilter(
            Filter.createEqualityFilter("objectCategory", "person"), Filter.createEqualityFilter("objectClass", "user"));

    private final SSLSocketFactory sockets;
    private final LDAPConnectionOptions options;
    private final String host;
    private final int port;
    private final String searchBase;
    private final String principal;
    private final String password;
    private final MeterRegistry meters;
    private final Clock clock;

    LdapsDirectoryAuthentication(SSLSocketFactory sockets, LDAPConnectionOptions options, String host, int port,
                                 String searchBase, String principal, String password, MeterRegistry meters, Clock clock) {
        this.sockets = sockets;
        this.options = options;
        this.host = host;
        this.port = port;
        this.searchBase = searchBase;
        this.principal = principal;
        this.password = password;
        this.meters = meters;
        this.clock = clock;
    }

    @Override
    public boolean authenticate(String externalId, String userPassword) {
        return observe("login", () -> {
            Optional<UUID> expected = parseGuid(externalId);
            if (expected.isEmpty() || userPassword == null || userPassword.isBlank()) {
                return Optional.empty();
            }
            UUID guid = expected.get();
            try (var connection = new LDAPConnection(sockets, options, host, port)) {
                connection.bind(principal, password);
                if (find(connection, guidFilter(guid)).filter(guid::equals).isEmpty()) {
                    return Optional.empty();
                }
                try {
                    // AD DS accepts the immutable GUID in braces as a simple bind name.
                    connection.bind("{" + guid + "}", userPassword);
                    return expected;
                } catch (LDAPException exception) {
                    if (exception.getResultCode() == ResultCode.INVALID_CREDENTIALS) {
                        return Optional.empty();
                    }
                    throw exception;
                }
            }
        }).isPresent();
    }

    @Override
    public Optional<UUID> findActiveIdentity(String accountName) {
        return observe("provision", () -> lookup(Filter.createORFilter(
                Filter.createEqualityFilter("sAMAccountName", accountName),
                Filter.createEqualityFilter("userPrincipalName", accountName))));
    }

    @Override
    public boolean isActive(String externalId) {
        return observe("refresh", () -> {
            Optional<UUID> parsed = parseGuid(externalId);
            if (parsed.isEmpty()) {
                return Optional.empty();
            }
            UUID guid = parsed.get();
            return lookup(guidFilter(guid)).filter(guid::equals);
        }).isPresent();
    }

    private Optional<UUID> lookup(Filter identity) throws LDAPException {
        try (var connection = new LDAPConnection(sockets, options, host, port)) {
            connection.bind(principal, password);
            return find(connection, identity);
        }
    }

    private Optional<UUID> find(LDAPConnection connection, Filter identity) throws LDAPException {
        var request = new SearchRequest(searchBase, SearchScope.SUB, Filter.createANDFilter(PERSON, identity),
                GUID, ACCOUNT_CONTROL, ACCOUNT_EXPIRES);
        request.setSizeLimit(2);
        var result = search(connection, request);
        if (result.getReferenceCount() > 0) {
            throw new LDAPException(ResultCode.REFERRAL);
        }
        if (result.getEntryCount() != 1) {
            return Optional.empty();
        }
        SearchResultEntry entry = result.getSearchEntries().getFirst();
        Integer control = entry.getAttributeValueAsInteger(ACCOUNT_CONTROL);
        Long expires = entry.getAttributeValueAsLong(ACCOUNT_EXPIRES);
        byte[] bytes = entry.getAttributeValueBytes(GUID);
        if (control == null || expires == null || bytes == null || bytes.length != 16) {
            throw new LDAPException(ResultCode.DECODING_ERROR);
        }
        long currentFileTime = (clock.millis() + WINDOWS_EPOCH_OFFSET_MILLIS) * 10_000L;
        if ((control & ACCOUNT_DISABLED) != 0
                || (expires != 0 && expires != Long.MAX_VALUE && expires <= currentFileTime)) {
            return Optional.empty();
        }
        return Optional.of(decodeGuid(bytes));
    }

    private SearchResult search(LDAPConnection connection, SearchRequest request) throws LDAPException {
        try {
            return connection.search(request);
        } catch (LDAPSearchException exception) {
            if (exception.getResultCode() == ResultCode.SIZE_LIMIT_EXCEEDED && exception.getEntryCount() >= 2) {
                // Two matches are enough to reject an ambiguous account name.
                return exception.getSearchResult();
            }
            throw exception;
        }
    }

    private static Optional<UUID> parseGuid(String externalId) {
        if (externalId == null || externalId.length() != 36) {
            return Optional.empty();
        }
        try {
            UUID guid = UUID.fromString(externalId);
            return guid.toString().equalsIgnoreCase(externalId) ? Optional.of(guid) : Optional.empty();
        } catch (IllegalArgumentException exception) {
            return Optional.empty();
        }
    }

    private static Filter guidFilter(UUID guid) {
        long high = guid.getMostSignificantBits();
        byte[] binary = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
                .putInt((int) (high >>> 32)).putShort((short) (high >>> 16)).putShort((short) high)
                .order(ByteOrder.BIG_ENDIAN).putLong(guid.getLeastSignificantBits()).array();
        return Filter.createEqualityFilter(GUID, binary);
    }

    private static UUID decodeGuid(byte[] binary) {
        ByteBuffer buffer = ByteBuffer.wrap(binary).order(ByteOrder.LITTLE_ENDIAN);
        long high = (Integer.toUnsignedLong(buffer.getInt()) << 32)
                | ((long) Short.toUnsignedInt(buffer.getShort()) << 16) | Short.toUnsignedInt(buffer.getShort());
        return new UUID(high, buffer.order(ByteOrder.BIG_ENDIAN).getLong());
    }

    private Optional<UUID> observe(String operation, DirectoryOperation action) {
        Timer.Sample elapsed = Timer.start(meters);
        String outcome = "unavailable";
        try {
            Optional<UUID> result = action.run();
            outcome = result.isPresent() ? "success" : "rejected";
            return result;
        } catch (LDAPException exception) {
            outcome = failureOutcome(exception);
            throw new Unavailable();
        } finally {
            elapsed.stop(meters.timer("identity.directory.operation", "operation", operation, "outcome", outcome));
            var event = switch (outcome) {
                case "success", "rejected" -> LOG.atDebug();
                default -> LOG.atWarn();
            };
            event.addKeyValue("operation", operation).addKeyValue("outcome", outcome)
                    .log("Active Directory operation completed");
        }
    }

    private static String failureOutcome(LDAPException exception) {
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof SSLException || cause instanceof CertificateException) {
                return "tls_error";
            }
            if (cause instanceof SocketTimeoutException) {
                return "timeout";
            }
        }
        return exception.getResultCode() == ResultCode.TIMEOUT ? "timeout" : "unavailable";
    }

    @FunctionalInterface
    private interface DirectoryOperation {
        Optional<UUID> run() throws LDAPException;
    }
}
