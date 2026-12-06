package com.alergoassist.patient.infrastructure.adapter.in.rest;

import com.alergoassist.patient.application.PatientFailure;
import com.alergoassist.patient.application.PatientService;
import com.alergoassist.patient.domain.model.InvalidPatient;
import jakarta.persistence.OptimisticLockException;
import jakarta.persistence.PessimisticLockException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.hibernate.exception.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.ObjectMapper;

@RestControllerAdvice
public class PatientProblems {

    private static final Logger LOG = LoggerFactory.getLogger(PatientProblems.class);
    private final ObjectMapper json;
    private final PatientService patients;

    public PatientProblems(ObjectMapper json, PatientService patients) {
        this.json = json;
        this.patients = patients;
    }

    record Problem(String type, String title, int status, String detail, String instance, UUID correlationId) {
    }

    @ExceptionHandler(InvalidPatient.class)
    ResponseEntity<Problem> invalid(InvalidPatient exception, HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, exception.getMessage(), request);
    }

    @ExceptionHandler(PatientFailure.class)
    ResponseEntity<Problem> patientFailure(PatientFailure exception, HttpServletRequest request) {
        HttpStatus status = switch (exception.kind()) {
            case UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case INELIGIBLE -> HttpStatus.valueOf(422);
            case BAD_GATEWAY -> HttpStatus.BAD_GATEWAY;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        if (status == HttpStatus.FORBIDDEN || status == HttpStatus.NOT_FOUND) {
            auditDenial(request);
        }
        if (status == HttpStatus.UNAUTHORIZED) {
            return ResponseEntity.status(status).header(HttpHeaders.WWW_AUTHENTICATE, "Bearer")
                    .contentType(MediaType.APPLICATION_PROBLEM_JSON).body(problem(status, exception.getMessage(), request));
        }
        return response(status, exception.getMessage(), request);
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    ResponseEntity<Problem> unreadable(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "Request body is invalid.", request);
    }

    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    ResponseEntity<Problem> invalidParameter(HttpServletRequest request) {
        return response(HttpStatus.BAD_REQUEST, "Request parameter is invalid.", request);
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Problem> other(Exception exception, HttpServletRequest request) {
        if (exception instanceof ErrorResponse error) {
            HttpStatus status = HttpStatus.valueOf(error.getStatusCode().value());
            return ResponseEntity.status(status).headers(error.getHeaders()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body(problem(status, status.getReasonPhrase() + ".", request));
        }
        for (Throwable cause = exception; cause != null; cause = cause.getCause()) {
            if (cause instanceof OptimisticLockingFailureException || cause instanceof OptimisticLockException) {
                return response(HttpStatus.CONFLICT, "Patient version is stale.", request);
            }
            if (cause instanceof PessimisticLockingFailureException || cause instanceof PessimisticLockException) {
                return response(HttpStatus.CONFLICT, "Patient was modified concurrently.", request);
            }
            if (cause instanceof ConstraintViolationException constraint
                    && "23505".equals(constraint.getSQLState())
                    && "uq_patients_document".equals(constraint.getConstraintName())) {
                return response(HttpStatus.CONFLICT, "A patient already uses this document.", request);
            }
            if (cause instanceof ConstraintViolationException constraint && "23505".equals(constraint.getSQLState())
                    && "uq_patient_assignments_open_patient".equals(constraint.getConstraintName())) {
                return response(HttpStatus.CONFLICT, "Patient assignment was modified concurrently.", request);
            }
            if (cause instanceof DataAccessResourceFailureException || cause instanceof CannotCreateTransactionException) {
                return response(HttpStatus.SERVICE_UNAVAILABLE, "Patient data is temporarily unavailable.", request);
            }
        }
        LOG.error("Patient request could not be completed");
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "The request could not be completed.", request);
    }

    public void reject(HttpServletRequest request, HttpServletResponse response, HttpStatus status, String detail)
            throws IOException {
        if (status == HttpStatus.FORBIDDEN) {
            auditDenial(request);
        }
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem(status, detail, request));
    }

    private void auditDenial(HttpServletRequest request) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            try {
                patients.recordDenial(PatientRequest.actor(jwt, request));
            } catch (RuntimeException ignored) {
                LOG.error("Patient access denial could not be recorded");
            }
        }
    }

    private ResponseEntity<Problem> response(HttpStatus status, String detail, HttpServletRequest request) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(status, detail, request));
    }

    private Problem problem(HttpStatus status, String detail, HttpServletRequest request) {
        UUID id = PatientRequest.correlationId(request);
        return new Problem("about:blank", status.getReasonPhrase(), status.value(), detail, "urn:uuid:" + id, id);
    }
}
