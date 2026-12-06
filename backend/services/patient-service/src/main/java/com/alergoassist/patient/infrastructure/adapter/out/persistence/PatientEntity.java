package com.alergoassist.patient.infrastructure.adapter.out.persistence;

import com.alergoassist.patient.domain.model.DocumentType;
import com.alergoassist.patient.domain.model.Patient;
import com.alergoassist.patient.domain.model.PatientDetails;
import com.alergoassist.patient.domain.model.PatientSex;
import com.alergoassist.patient.domain.model.PatientStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;

@Entity
@Table(name = "patients")
class PatientEntity {

    @Id
    @Column(name = "id")
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(name = "document_type", nullable = false, length = 20)
    private DocumentType documentType;

    @Column(name = "document_number", nullable = false, length = 30)
    private String documentNumber;

    @Column(name = "first_name", nullable = false, length = 100)
    private String firstName;

    @Column(name = "last_name", nullable = false, length = 100)
    private String lastName;

    @Column(name = "birth_date", nullable = false)
    private LocalDate birthDate;

    @Enumerated(EnumType.STRING)
    @Column(name = "sex", nullable = false, length = 20)
    private PatientSex sex;

    @Column(name = "email", length = 254)
    private String email;

    @Column(name = "phone", length = 30)
    private String phone;

    @Column(name = "address", length = 255)
    private String address;

    @Column(name = "emergency_contact_name", length = 150)
    private String emergencyContactName;

    @Column(name = "emergency_contact_phone", length = 30)
    private String emergencyContactPhone;

    @Column(name = "guardian_name", length = 150)
    private String guardianName;

    @Column(name = "guardian_phone", length = 30)
    private String guardianPhone;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20)
    private PatientStatus status;

    @Column(name = "created_by", nullable = false, updatable = false)
    private UUID createdBy;

    @Column(name = "updated_by", nullable = false)
    private UUID updatedBy;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    protected PatientEntity() {
    }

    PatientEntity(Patient patient) {
        id = patient.id();
        createdBy = patient.createdBy();
        createdAt = patient.createdAt();
        applyChanges(patient);
    }

    void applyChanges(Patient patient) {
        PatientDetails details = patient.details();
        documentType = details.documentType();
        documentNumber = details.documentNumber();
        firstName = details.firstName();
        lastName = details.lastName();
        birthDate = details.birthDate();
        sex = details.sex();
        email = details.email();
        phone = details.phone();
        address = details.address();
        emergencyContactName = details.emergencyContactName();
        emergencyContactPhone = details.emergencyContactPhone();
        guardianName = details.guardianName();
        guardianPhone = details.guardianPhone();
        status = patient.status();
        updatedBy = patient.updatedBy();
        updatedAt = patient.updatedAt();
    }

    Patient toPatient() {
        var details = new PatientDetails(documentType, documentNumber, firstName, lastName, birthDate, sex,
                email, phone, address, emergencyContactName, emergencyContactPhone, guardianName, guardianPhone);
        return new Patient(id, details, status, createdBy, updatedBy, createdAt, updatedAt, version);
    }
}
