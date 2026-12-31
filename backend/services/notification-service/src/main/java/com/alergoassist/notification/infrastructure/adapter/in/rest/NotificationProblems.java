package com.alergoassist.notification.infrastructure.adapter.in.rest;

import com.alergoassist.notification.application.NotificationApplicationService.NotificationNotFound;
import com.alergoassist.notification.application.NotificationApplicationService.InvalidCursor;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.ErrorResponseException;

@RestControllerAdvice
public class NotificationProblems {
    @ExceptionHandler(NotificationNotFound.class)
    ErrorResponseException notFound() { return new ErrorResponseException(HttpStatus.NOT_FOUND); }

    @ExceptionHandler(InvalidCursor.class)
    ErrorResponseException invalidCursor() { return new ErrorResponseException(HttpStatus.BAD_REQUEST); }
}
