package com.alergoassist.identity.infrastructure.adapter.in.rest;

import com.alergoassist.identity.application.service.SecurityRejectionAudit;
import com.alergoassist.identity.application.service.SecurityRejectionAudit.Reason;
import com.alergoassist.identity.domain.exception.IdentityException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.ConstraintViolationException;
import java.io.IOException;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.transaction.TransactionException;
import org.springframework.web.ErrorResponse;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.method.annotation.HandlerMethodValidationException;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import tools.jackson.databind.ObjectMapper;

@RestControllerAdvice
public class ApiProblems {
    private static final Logger LOG = LoggerFactory.getLogger(ApiProblems.class);
    private final ObjectMapper json;
    private final SecurityRejectionAudit audit;

    public ApiProblems(ObjectMapper json, SecurityRejectionAudit audit) {
        this.json = json;
        this.audit = audit;
    }

    @ExceptionHandler(IdentityException.class)
    ResponseEntity<ProblemDetail> business(IdentityException exception, HttpServletRequest request) {
        HttpStatus status = switch (exception.kind()) {
            case INVALID -> HttpStatus.BAD_REQUEST;
            case UNAUTHENTICATED -> HttpStatus.UNAUTHORIZED;
            case FORBIDDEN -> HttpStatus.FORBIDDEN;
            case NOT_FOUND -> HttpStatus.NOT_FOUND;
            case CONFLICT -> HttpStatus.CONFLICT;
            case DIRECTORY_UNAVAILABLE -> HttpStatus.SERVICE_UNAVAILABLE;
        };
        if (status == HttpStatus.FORBIDDEN) {
            auditDenial(request, Reason.OPERATION_DENIED);
        }
        return ResponseEntity.status(status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(detail(status, exception.getMessage(), request));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, HandlerMethodValidationException.class,
            HttpMessageNotReadableException.class, ConstraintViolationException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalid(HttpServletRequest request) {
        return ResponseEntity.badRequest().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(detail(HttpStatus.BAD_REQUEST, "Request validation failed.", request));
    }

    @ExceptionHandler(Exception.class)
    ResponseEntity<ProblemDetail> other(Exception exception, HttpServletRequest request) {
        if (exception instanceof ErrorResponse error) {
            HttpStatus status = HttpStatus.valueOf(error.getStatusCode().value());
            return ResponseEntity.status(status).headers(error.getHeaders()).contentType(MediaType.APPLICATION_PROBLEM_JSON)
                    .body(detail(status, status.getReasonPhrase(), request));
        }
        LOG.atError().addKeyValue("exception_type", exception.getClass().getName()).log("Identity request failed");
        return ResponseEntity.internalServerError().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .body(detail(HttpStatus.INTERNAL_SERVER_ERROR, "The request could not be completed.", request));
    }

    public void reject(HttpServletRequest request, HttpServletResponse response,
                       HttpStatus status, String message) throws IOException {
        ProblemDetail problem = detail(status, message, request);
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("type", problem.getType());
        body.put("title", problem.getTitle());
        body.put("status", problem.getStatus());
        body.put("detail", problem.getDetail());
        body.put("correlationId", problem.getProperties().get("correlationId"));
        response.setStatus(status.value());
        response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
        json.writeValue(response.getOutputStream(), body);
    }

    public void auditDenial(HttpServletRequest request, Reason reason) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        UUID actor = authentication != null && authentication.getPrincipal() instanceof Jwt jwt
                ? UUID.fromString(jwt.getSubject()) : null;
        try {
            audit.record(reason, actor, "authorization", null, RequestContext.from(request));
        } catch (DataAccessException | TransactionException exception) {
            LOG.atError().addKeyValue("exception_type", exception.getClass().getName())
                    .log("Could not persist denied access");
        }
    }

    private ProblemDetail detail(HttpStatus status, String message, HttpServletRequest request) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, message);
        problem.setType(URI.create("about:blank"));
        problem.setProperty("correlationId", RequestContext.from(request).correlationId());
        return problem;
    }
}
