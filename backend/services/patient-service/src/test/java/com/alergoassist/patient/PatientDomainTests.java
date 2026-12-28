package com.alergoassist.patient;

import com.alergoassist.patient.domain.model.DocumentType;
import com.alergoassist.patient.domain.model.InvalidPatient;
import com.alergoassist.patient.domain.model.Patient;
import com.alergoassist.patient.domain.model.PatientDetails;
import com.alergoassist.patient.domain.model.PatientSex;
import com.alergoassist.patient.domain.model.PatientStatus;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PatientDomainTests {

    private static final Instant BEFORE_ADULTHOOD = Instant.parse("2026-07-21T04:59:59Z");
    private static final Instant ADULTHOOD = Instant.parse("2026-07-21T05:00:00Z");
    private static final UUID ACTOR = UUID.randomUUID();

    @Test
    void usesTheClinicBirthdayBoundaryForGuardianRequirements() {
        var details = details(DocumentType.OTHER, "p-1", LocalDate.of(2008, 7, 21), null, null, null, null);
        assertThatThrownBy(() -> Patient.register(details, ACTOR, BEFORE_ADULTHOOD))
                .isInstanceOf(InvalidPatient.class).hasMessageContaining("guardian");
        assertThat(Patient.register(details, ACTOR, ADULTHOOD).status()).isEqualTo(PatientStatus.ACTIVE);
        var withGuardian = details(DocumentType.OTHER, "p-1", LocalDate.of(2008, 7, 21), "Guardian", "+593-000-000-000",
                null, null);
        assertThat(Patient.register(withGuardian, ACTOR, BEFORE_ADULTHOOD).details().guardianName()).isEqualTo("Guardian");
    }

    @Test
    void rejectsBirthDatesThatAreFutureInGuayaquil() {
        var details = details(DocumentType.PASSPORT, "P001", LocalDate.of(2026, 7, 21), "Guardian", "+593-000-000-000",
                null, null);
        assertThatThrownBy(() -> Patient.register(details, ACTOR, BEFORE_ADULTHOOD))
                .isInstanceOf(InvalidPatient.class).hasMessageContaining("future");
    }

    @ParameterizedTest
    @ValueSource(strings = {"0100000009", "3040000006", "3050000003"})
    void acceptsSupportedEcuadorianNationalIdPrefixesAndChecksums(String number) {
        var details = details(DocumentType.NATIONAL_ID, number, LocalDate.of(1990, 1, 1), null, null, null, null);
        assertThat(Patient.register(details, ACTOR, ADULTHOOD).details().documentNumber()).isEqualTo(number);
    }

    @ParameterizedTest
    @ValueSource(strings = {"0100000008", "0000000000", "3000000004", "0160000006", "12-3456", "A123", "1234567890123"})
    void rejectsUnsupportedEcuadorianNationalIds(String number) {
        var details = details(DocumentType.NATIONAL_ID, number, LocalDate.of(1990, 1, 1), null, null, null, null);
        assertThatThrownBy(() -> Patient.register(details, ACTOR, ADULTHOOD))
                .isInstanceOf(InvalidPatient.class).hasMessageContaining("National ID");
    }

    @Test
    void normalizesLettersWithoutRemovingInternalCharactersOrValidatingPassportAsNationalId() {
        var details = details(DocumentType.PASSPORT, "\u00a0 éß-00 / z\u2003", LocalDate.of(1990, 1, 1),
                null, null, null, null);
        assertThat(Patient.register(details, ACTOR, ADULTHOOD).details().documentNumber()).isEqualTo("ÉSS-00 / Z");
    }

    @Test
    void validatesSuppliedContactFormatsAndNormalizedDocumentLength() {
        LocalDate birth = LocalDate.of(1990, 1, 1);
        assertThatThrownBy(() -> Patient.register(details(DocumentType.OTHER, "A", birth, null, null, "wrong@", null),
                ACTOR, ADULTHOOD)).isInstanceOf(InvalidPatient.class).hasMessageContaining("Email");
        assertThatThrownBy(() -> Patient.register(details(DocumentType.OTHER, "A", birth, null, null, null, "+(---)"),
                ACTOR, ADULTHOOD)).isInstanceOf(InvalidPatient.class).hasMessageContaining("Phone");
        assertThatThrownBy(() -> Patient.register(details(DocumentType.OTHER, "ß".repeat(16), birth, null, null,
                null, null), ACTOR, ADULTHOOD)).isInstanceOf(InvalidPatient.class).hasMessageContaining("Document number");
    }

    private PatientDetails details(DocumentType type, String number, LocalDate birth, String guardian,
                                   String guardianPhone, String email, String phone) {
        return new PatientDetails(type, number, "Synthetic", "Patient", birth, PatientSex.UNKNOWN, email, phone,
                null, null, null, guardian, guardianPhone);
    }
}
