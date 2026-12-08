package se.cloudneutral.betting.customer.web;

import java.lang.reflect.UndeclaredThrowableException;
import java.net.URI;
import java.sql.SQLException;
import java.util.Objects;

import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.dao.DataIntegrityViolationException;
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
import se.cloudneutral.betting.customer.service.InvalidStateTransitionException;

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

    /**
     * A unique constraint (23505), in practice a registration with an email that is already taken.
     * Answered with a generic detail: the database message names the constraint and echoes the
     * value. Other integrity violations are still unexpected and fall through to {@link #handleAny}.
     */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ProblemDetail handleDataIntegrityViolation(DataIntegrityViolationException ex) {
        if (!isUniqueViolation(ex)) {
            return handleAny(ex);
        }
        logger.info("Unique constraint violation, responding with 409: " + ex.getMostSpecificCause().getMessage());
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "The request conflicts with an existing resource");
        problem.setTitle("Conflict");
        return problem;
    }

    private static final String UNIQUE_VIOLATION = "23505";

    static boolean isUniqueViolation(Throwable ex) {
        for (Throwable t = ex; t != null; t = t.getCause()) {
            // A batched insert reports the failing statement through getNextException
            for (SQLException sql = t instanceof SQLException e ? e : null; sql != null; sql = sql.getNextException()) {
                if (UNIQUE_VIOLATION.equals(sql.getSQLState())) {
                    return true;
                }
            }
            if (t.getCause() == t) {
                break;
            }
        }
        return false;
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

    /**
     * The operation is not legal in the current order state, for example paying a cancelled order.
     */
    @ExceptionHandler(InvalidStateTransitionException.class)
    public ProblemDetail handleInvalidStateTransition(InvalidStateTransitionException ex) {
        return problem(HttpStatus.CONFLICT,
                ProblemTypes.INVALID_STATE, "Invalid customer state", ex.getMessage());
    }

    static ProblemDetail problem(HttpStatus status, URI type, String title, String detail) {
        ProblemDetail problem = ProblemDetail.forStatusAndDetail(status, detail);
        problem.setType(type);
        problem.setTitle(title);
        return problem;
    }
}

