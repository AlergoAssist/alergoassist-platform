package com.alergoassist.patient.application;

public class PatientFailure extends RuntimeException {

    public enum Kind { UNAUTHENTICATED, FORBIDDEN, NOT_FOUND, CONFLICT, INELIGIBLE, BAD_GATEWAY, UNAVAILABLE }

    private final Kind kind;

    public PatientFailure(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
