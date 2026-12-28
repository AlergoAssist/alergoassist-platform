package com.alergoassist.patient.domain.model;

public class InvalidPatient extends RuntimeException {

    public InvalidPatient(String message) {
        super(message);
    }
}
