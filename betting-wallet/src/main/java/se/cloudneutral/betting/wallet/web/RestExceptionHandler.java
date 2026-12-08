package se.cloudneutral.betting.wallet.web;

import java.lang.reflect.UndeclaredThrowableException;
import java.net.URI;
import java.util.Objects;

import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.ServletRequestBindingException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.context.request.WebRequest;
import org.springframework.web.servlet.mvc.method.annotation.ResponseEntityExceptionHandler;

import se.cloudneutral.betting.api.http.NoSuchResourceException;
import se.cloudneutral.betting.api.http.ProblemTypes;
import se.cloudneutral.betting.api.http.WebConstants;
import se.cloudneutral.betting.core.idempotency.IdempotencyException;

@RestControllerAdvice
public class RestExceptionHandler extends ResponseEntityExceptionHandler {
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

    @Override
    protected ResponseEntity<Object> handleServletRequestBindingException(
            ServletRequestBindingException ex, HttpHeaders headers, HttpStatusCode status, WebRequest request) {
        if (ex instanceof MissingRequestHeaderException missing
            && WebConstants.HEADER_IDEMPOTENCY_KEY.equalsIgnoreCase(missing.getHeaderName())) {
            ProblemDetail problem = ex.getBody();
            problem.setType(ProblemTypes.IDEMPOTENCY_KEY_REQUIRED);
            problem.setTitle("Idempotency key required");
            problem.setDetail("Placing an order requires an '%s' header identifying the attempt"
                    .formatted(WebConstants.HEADER_IDEMPOTENCY_KEY));
        }
        return super.handleServletRequestBindingException(ex, headers, status, request);
    }

    @ExceptionHandler(IdempotencyException.class)
    public ProblemDetail handle(IdempotencyException exception) {
        return switch (exception.getReason()) {
            case FINGERPRINT_MISMATCH -> problem(HttpStatus.UNPROCESSABLE_CONTENT,
                    ProblemTypes.IDEMPOTENCY_KEY_REUSED, "Idempotency key reused", exception.getMessage());
            case RECORD_LOST -> problem(HttpStatus.CONFLICT,
                    ProblemTypes.IDEMPOTENCY_RECORD_LOST, "Idempotency record lost", exception.getMessage());
        };
    }

    @ExceptionHandler(NoSuchResourceException.class)
    public ProblemDetail handleNoSuchResourceException(NoSuchResourceException ex) {
        return problem(HttpStatus.UNPROCESSABLE_CONTENT,
                ProblemTypes.UNKNOWN_REFERENCE, "Unknown resource reference", ex.getMessage());
    }

    static ProblemDetail problem(HttpStatus status, URI type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        return problem;
    }
}

