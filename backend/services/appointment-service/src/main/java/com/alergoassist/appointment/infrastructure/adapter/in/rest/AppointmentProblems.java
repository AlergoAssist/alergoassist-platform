package com.alergoassist.appointment.infrastructure.adapter.in.rest;

import com.alergoassist.appointment.domain.AppointmentFailure;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.sql.SQLException;
import java.time.DateTimeException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import tools.jackson.databind.ObjectMapper;

@RestControllerAdvice
public class AppointmentProblems {

    private static final Logger LOG = LoggerFactory.getLogger(AppointmentProblems.class);
    private final ObjectMapper json;

    public AppointmentProblems(ObjectMapper json) {
        this.json = json;
    }

    record Problem(String type, String title, int status, String detail, String instance, UUID correlationId) {}

    @ExceptionHandler(AppointmentFailure.class)
    ResponseEntity<Problem> business(AppointmentFailure failure, HttpServletRequest request) {
        HttpStatus status = switch (failure.kind()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case INELIGIBLE -> HttpStatus.valueOf(422);
            case BAD_GATEWAY -> HttpStatus.BAD_GATEWAY;
            case UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        return respond(request, status, failure.getMessage());
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, DateTimeException.class,
            jakarta.validation.ConstraintViolationException.class})
    ResponseEntity<Problem> invalid(HttpServletRequest request) {
        return respond(request, HttpStatus.BAD_REQUEST, "Request data is invalid.");
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<Problem> handle(Exception failure, HttpServletRequest request) {
        if (failure instanceof ErrorResponse error) {
            var status = HttpStatus.valueOf(error.getStatusCode().value());
            return ResponseEntity.status(status).headers(error.getHeaders()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body(problem(request, status));
        }
        for (Throwable cause = failure; cause != null; cause = cause.getCause()) {
            if (cause instanceof SQLException sql
                    && ("23P01".equals(sql.getSQLState()) || "40P01".equals(sql.getSQLState())
                        || "40001".equals(sql.getSQLState()))) {
                return respond(request, HttpStatus.CONFLICT, "The appointment conflicts with a concurrent change.");
            }
        }
        if (failure instanceof org.springframework.dao.DataAccessResourceFailureException
                || failure instanceof org.springframework.transaction.CannotCreateTransactionException) {
            return respond(request, HttpStatus.SERVICE_UNAVAILABLE, "The appointment database is temporarily unavailable.");
        }
        LOG.error("Appointment request could not be completed");
        return ResponseEntity.internalServerError().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(request, HttpStatus.INTERNAL_SERVER_ERROR));
    }

    public void reject(HttpServletRequest request, HttpServletResponse response, HttpStatus status) throws IOException {
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), problem(request, status));
    }

    private Problem problem(HttpServletRequest request, HttpStatus status) {
        return problem(request, status, status.getReasonPhrase() + ".");
    }

    private ResponseEntity<Problem> respond(HttpServletRequest request, HttpStatus status, String detail) {
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(problem(request, status, detail));
    }

    private Problem problem(HttpServletRequest request, HttpStatus status, String detail) {
        UUID id = AppointmentRequest.correlationId(request);
        return new Problem("about:blank", status.getReasonPhrase(), status.value(),
                detail, "urn:uuid:" + id, id);
    }
}
