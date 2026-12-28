package com.alergoassist.identity.domain.exception;

public final class IdentityException extends RuntimeException {
    public enum Kind { INVALID, UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONFLICT, DIRECTORY_UNAVAILABLE }

    private final Kind kind;

    private IdentityException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() { return kind; }

    public static IdentityException invalid(String message) {
        return new IdentityException(Kind.INVALID, message);
    }

    public static IdentityException unauthenticated() {
        return new IdentityException(Kind.UNAUTHENTICATED, "Authentication failed.");
    }

    public static IdentityException forbidden() {
        return new IdentityException(Kind.FORBIDDEN, "Access denied.");
    }

    public static IdentityException notFound() {
        return new IdentityException(Kind.NOT_FOUND, "Resource not found.");
    }

    public static IdentityException conflict(String message) {
        return new IdentityException(Kind.CONFLICT, message);
    }

    public static IdentityException directoryUnavailable() {
        return new IdentityException(Kind.DIRECTORY_UNAVAILABLE, "Directory service is unavailable.");
    }

}
