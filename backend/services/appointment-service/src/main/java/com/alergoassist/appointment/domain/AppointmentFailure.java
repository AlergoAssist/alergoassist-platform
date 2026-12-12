package com.alergoassist.appointment.domain;

public class AppointmentFailure extends RuntimeException {

    public enum Kind { INVALID, FORBIDDEN, NOT_FOUND, CONFLICT, INELIGIBLE, BAD_GATEWAY, UNAVAILABLE }

    private final Kind kind;

    public AppointmentFailure(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}
