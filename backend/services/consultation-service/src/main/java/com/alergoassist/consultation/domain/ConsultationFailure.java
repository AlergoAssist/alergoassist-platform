package com.alergoassist.consultation.domain;

public class ConsultationFailure extends RuntimeException {
    public enum Kind { INVALID, NOT_FOUND, FORBIDDEN, CONFLICT, DEPENDENCY }
    private final Kind kind;
    public ConsultationFailure(Kind kind, String message) { super(message); this.kind = kind; }
    public Kind kind() { return kind; }
}
