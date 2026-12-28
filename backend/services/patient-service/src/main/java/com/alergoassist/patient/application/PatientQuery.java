package com.alergoassist.patient.application;

import com.alergoassist.patient.domain.model.InvalidPatient;
import com.alergoassist.patient.domain.model.PatientStatus;
import java.util.UUID;

public record PatientQuery(int page, int size, String search, PatientStatus status, UUID doctorId,
        SortField sortField, boolean descending) {

    public enum SortField { FIRST_NAME, LAST_NAME, CREATED_AT }

    public PatientQuery {
        validatePage(page, size);
        if (search != null && (search.indexOf(0) >= 0 || search.codePointCount(0, search.length()) > 100)) {
            throw new InvalidPatient("Search has an invalid length or character.");
        }
        if (search != null) {
            search = search.strip();
        }
    }

    static void validatePage(int page, int size) {
        if (page < 0 || size < 1 || size > 100) {
            throw new InvalidPatient("Page must be non-negative and size must be between 1 and 100.");
        }
    }
}
