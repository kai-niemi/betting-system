package se.cloudneutral.betting.wagering.web;

import java.lang.reflect.UndeclaredThrowableException;
import java.util.Objects;

import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.lang.Nullable;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.wagering.service.NoSuchBetException;
import se.cloudneutral.betting.wagering.service.NoSuchRaceException;

@RestControllerAdvice
public class RestExceptionHandler extends ResponseEntityExceptionHandler {
    @Nullable
    protected ResponseEntity<Object> handleExceptionInternal(
            Exception ex, @Nullable Object body, HttpHeaders headers, HttpStatusCode statusCode, WebRequest request) {
        // Only server errors are errors; client errors (404 favicon, 400 validation) are routine
        if (statusCode.is5xxServerError()) {
            logger.error("Internal server error", ex);
        } else {
            if (logger.isDebugEnabled()) {
                logger.debug("Client error " + statusCode.value() + ": " + ex); // inherited commons-logging Log
            }
        }
        return super.handleExceptionInternal(ex, body, headers, statusCode, request);
    }

    @ExceptionHandler({Exception.class})
    public ProblemDetail handleAny(Throwable ex) {
        if (ex instanceof UndeclaredThrowableException) {
            ex = ((UndeclaredThrowableException) ex).getUndeclaredThrowable();
        }

        ResponseStatus responseStatus = AnnotationUtils.findAnnotation(ex.getClass(), ResponseStatus.class);
        HttpStatus status = responseStatus != null ? responseStatus.code() : HttpStatus.INTERNAL_SERVER_ERROR;
        if (status.is5xxServerError()) {
            // Never the exception message: it can leak SQL, constraint names and emails
            logger.error("Unhandled exception, responding with " + status.value(), ex);
            return ProblemDetail.forStatusAndDetail(status, WebConstants.SERVER_ERROR_DETAIL);
        }
        return ProblemDetail.forStatusAndDetail(status, Objects.toString(ex));
    }

    @ExceptionHandler(NoSuchRaceException.class)
    public ProblemDetail handleNoSuchRaceException(NoSuchRaceException ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                ex.getMessage());
        problemDetail.setTitle("Race Not Found");
        return problemDetail;
    }

    @ExceptionHandler(NoSuchBetException.class)
    public ProblemDetail handleNoSuchBetException(NoSuchBetException ex) {
        ProblemDetail problemDetail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND,
                ex.getMessage());
        problemDetail.setTitle("Bet Not Found");
        return problemDetail;
    }

}
