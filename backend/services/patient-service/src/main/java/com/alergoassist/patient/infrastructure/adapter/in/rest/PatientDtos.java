package com.alergoassist.patient.infrastructure.adapter.in.rest;

import com.alergoassist.patient.application.PatientService;
import com.alergoassist.patient.application.port.out.AssignmentRepository;
import com.alergoassist.patient.domain.model.DocumentType;
import com.alergoassist.patient.domain.model.PatientDetails;
import com.alergoassist.patient.domain.model.PatientSex;
import com.alergoassist.patient.domain.model.PatientStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

final class PatientDtos {

    private PatientDtos() {
    }

    private interface Demographics {
        DocumentType documentType();

        String documentNumber();

        String firstName();

        String lastName();

        LocalDate birthDate();

        PatientSex sex();

        String email();

        String phone();

        String address();

        String emergencyContactName();

        String emergencyContactPhone();

        String guardianName();

        String guardianPhone();

        default PatientDetails details() {
            return new PatientDetails(documentType(), documentNumber(), firstName(), lastName(), birthDate(), sex(),
                    email(), phone(), address(), emergencyContactName(), emergencyContactPhone(), guardianName(),
                    guardianPhone());
        }
    }

    record PatientCreate(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) DocumentType documentType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String documentNumber,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String lastName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate birthDate,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientSex sex,
            String email,
            String phone,
            String address,
            String emergencyContactName,
            String emergencyContactPhone,
            String guardianName,
            String guardianPhone) implements Demographics {
    }

    record PatientUpdate(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) DocumentType documentType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String documentNumber,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String lastName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate birthDate,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientSex sex,
            String email,
            String phone,
            String address,
            String emergencyContactName,
            String emergencyContactPhone,
            String guardianName,
            String guardianPhone,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long version) implements Demographics {
    }

    record PatientStatusUpdate(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String reason,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long version) {
    }

    @Schema(oneOf = {PatientBasic.class, PatientClinical.class, PatientAdministrative.class})
    sealed interface PatientResponse permits PatientBasic, PatientClinical, PatientAdministrative {
    }

    record PatientBasic(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String lastName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate birthDate,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientSex sex,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID doctorId) implements PatientResponse {
    }

    record PatientClinical(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String lastName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate birthDate,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientSex sex,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID doctorId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) DocumentType documentType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String documentNumber,
            String email,
            String phone,
            String emergencyContactName,
            String emergencyContactPhone,
            String guardianName,
            String guardianPhone) implements PatientResponse {
    }

    record PatientAdministrative(
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String firstName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String lastName,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) LocalDate birthDate,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientSex sex,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID id,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) PatientStatus status,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID doctorId,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) DocumentType documentType,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) String documentNumber,
            String email,
            String phone,
            String emergencyContactName,
            String emergencyContactPhone,
            String guardianName,
            String guardianPhone,
            String address,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) long version,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant createdAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Instant updatedAt,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID createdBy,
            @Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID updatedBy) implements PatientResponse {
    }

    record PatientPage(List<PatientResponse> content, int page, int size, long totalElements, long totalPages) {
    }

    record AssignmentRequest(@Schema(requiredMode = Schema.RequiredMode.REQUIRED) UUID doctorId,
            String reason, @Schema(requiredMode = Schema.RequiredMode.REQUIRED) Long version) {
    }

    record Assignment(UUID id, UUID doctorId, Instant assignedAt, UUID assignedBy, Instant endedAt,
            UUID endedBy, String assignmentReason, String endReason, boolean active) {
    }

    record AssignmentResult(Assignment assignment, long version) {
    }

    record AssignmentPage(List<Assignment> content, int page, int size, long totalElements, long totalPages) {
    }

    static Assignment assignment(AssignmentRepository.Assignment row) {
        return new Assignment(row.id(), row.doctorId(), row.assignedAt(), row.assignedBy(), row.endedAt(),
                row.endedBy(), row.assignmentReason(), row.endReason(), row.endedAt() == null);
    }

    static PatientResponse from(PatientService.View view) {
        var patient = view.patient();
        var details = patient.details();
        return switch (view.projection()) {
            case BASIC -> new PatientBasic(details.firstName(), details.lastName(), details.birthDate(), details.sex(),
                    patient.id(), patient.status(), view.doctorId());
            case CLINICAL -> new PatientClinical(details.firstName(), details.lastName(), details.birthDate(), details.sex(),
                    patient.id(), patient.status(), view.doctorId(), details.documentType(),
                    details.documentNumber(), details.email(), details.phone(),
                    details.emergencyContactName(), details.emergencyContactPhone(),
                    details.guardianName(), details.guardianPhone());
            case ADMINISTRATIVE -> administrative(view);
        };
    }

    static PatientAdministrative administrative(PatientService.View view) {
        var patient = view.patient();
        var details = patient.details();
        return new PatientAdministrative(details.firstName(), details.lastName(), details.birthDate(), details.sex(),
                    patient.id(), patient.status(), view.doctorId(), details.documentType(),
                    details.documentNumber(), details.email(), details.phone(),
                    details.emergencyContactName(), details.emergencyContactPhone(),
                    details.guardianName(), details.guardianPhone(), details.address(),
                    patient.version(), patient.createdAt(), patient.updatedAt(),
                    patient.createdBy(), patient.updatedBy());
    }
}
