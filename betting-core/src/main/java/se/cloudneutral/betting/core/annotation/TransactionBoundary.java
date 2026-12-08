package se.cloudneutral.betting.core.annotation;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Inherited;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

import org.springframework.core.annotation.AliasFor;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import se.cloudneutral.betting.core.aspect.TransactionRetryPredicate;

/**
 * Indicates the annotated class or method is a transactional service boundary. Its architectural role is to
 * delegate to control services or repositories to perform actual business logic processing in
 * the context of a new transaction.
 * <p/>
 * Marks the annotated class as {@link org.springframework.transaction.annotation.Transactional @Transactional}
 * with propagation level {@link org.springframework.transaction.annotation.Propagation#REQUIRES_NEW REQUIRES_NEW},
 * clearly indicating that a new transaction is started before method entry.
 */
@Inherited
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target({ElementType.TYPE, ElementType.METHOD})
@Transactional(propagation = Propagation.REQUIRES_NEW)
// 40001 conflicts usually clear in milliseconds, so start at 50 ms (not the 1 s default), and
// add jitter so transactions that conflicted together don't retry in lockstep
@Retryable(predicate = TransactionRetryPredicate.class,
        maxRetries = 5,
        delay = 50,
        jitter = 25,
        multiplier = 1.5,
        maxDelay = 15_000)
public @interface TransactionBoundary {
    /**
     * Sets the 'transaction_read_only' session variable.
     */
    @AliasFor(annotation = Transactional.class, attribute = "readOnly")
    boolean readOnly() default false;

    /**
     * Sets the 'idle_in_transaction_session_timeout' session variable.
     */
    String idleTimeout() default "0s";

    /**
     * Always sets the transaction priority, if not set to the default (normal).
     */
    TransactionPriority priority() default TransactionPriority.NORMAL;

    /**
     * Sets the 'application_name' session variable.
     */
    String applicationName() default "(empty)";
}
