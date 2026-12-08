package se.cloudneutral.betting.core.aspect;

import java.lang.reflect.Method;
import java.sql.SQLException;
import java.util.List;
import java.util.function.Supplier;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.slf4j.LoggerFactory;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.resilience.annotation.Retryable;
import org.springframework.resilience.retry.MethodRetryPredicate;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;

import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.tuple;

@Tag("unit")
class TransactionRetryPredicateTest {
    private static final Method METHOD = TransactionRetryPredicateTest.class.getDeclaredMethods()[0];

    private final ListAppender<ILoggingEvent> logs = new ListAppender<>();

    private final Logger logger = (Logger) LoggerFactory.getLogger(TransactionRetryPredicate.class);

    private Level originalLevel;

    @BeforeEach
    void attachAppender() {
        originalLevel = logger.getLevel();
        logger.setLevel(Level.DEBUG);
        logs.start();
        logger.addAppender(logs);
    }

    @AfterEach
    void detachAppender() {
        logger.detachAppender(logs);
        logger.setLevel(originalLevel);
    }

    static List<Supplier<MethodRetryPredicate>> predicates() {
        return List.of(TransactionRetryPredicate::new, ExceptionClassifier::new);
    }

    @Test
    void serializationFailureIsRetried() {
        for (Supplier<MethodRetryPredicate> predicate : predicates()) {
            assertThat(predicate.get().shouldRetry(METHOD, new SQLException("restart", "40001"))).isTrue();
            // Wrapped, as Spring and Hibernate deliver it: the most specific cause decides
            assertThat(predicate.get().shouldRetry(METHOD,
                    new DataIntegrityViolationException("wrapped", new SQLException("restart", "40001")))).isTrue();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"40003", "23505", "57014", "08006"})
    void otherSqlStatesAreNotRetried(String sqlState) {
        // 40003 (ambiguous commit) is deliberately not retried here (see README, failure handling)
        for (Supplier<MethodRetryPredicate> predicate : predicates()) {
            assertThat(predicate.get().shouldRetry(METHOD, new SQLException("x", sqlState))).isFalse();
        }
    }

    @Test
    void nonSqlExceptionsAndNullAreNotRetried() {
        for (Supplier<MethodRetryPredicate> predicate : predicates()) {
            assertThat(predicate.get().shouldRetry(METHOD, new IllegalStateException("business"))).isFalse();
            assertThat(predicate.get().shouldRetry(METHOD, null)).isFalse();
        }
    }

    @Test
    void disabledPredicateNeverRetries() {
        TransactionRetryPredicate retry = new TransactionRetryPredicate();
        retry.setEnabled(false);
        assertThat(retry.shouldRetry(METHOD, new SQLException("restart", "40001"))).isFalse();

        ExceptionClassifier classifier = new ExceptionClassifier();
        classifier.setEnabled(false);
        assertThat(classifier.shouldRetry(METHOD, new SQLException("restart", "40001"))).isFalse();
    }

    @Test
    void transientErrorIsNotLoggedAsNonTransient() {
        // Must not log both "Transient SQL exception detected" and "Non-transient exception"
        new TransactionRetryPredicate().shouldRetry(METHOD, new SQLException("restart", "40001"));

        assertThat(logs.list).extracting(ILoggingEvent::getFormattedMessage)
                .anyMatch(m -> m.startsWith("Transient SQL exception"))
                .noneMatch(m -> m.startsWith("Non-transient exception"));
    }

    @Test
    void nonTransientErrorIsLoggedAsNonTransient() {
        TransactionRetryPredicate retry = new TransactionRetryPredicate();

        // A non-transient SQL error is worth a warning
        retry.shouldRetry(METHOD, new DataIntegrityViolationException("dup", new SQLException("dup", "23505")));
        // A business rejection is not
        retry.shouldRetry(METHOD, new IllegalStateException("business"));

        assertThat(logs.list).extracting(ILoggingEvent::getLevel, ILoggingEvent::getFormattedMessage)
                .containsExactly(
                        tuple(Level.WARN,
                                "Non-transient exception class org.springframework.dao.DataIntegrityViolationException"),
                        tuple(Level.DEBUG, "Non-transient exception class java.lang.IllegalStateException"));
    }

    @Test
    void retryPolicyOnTransactionBoundary() {
        // maxDelay is 15 s (15_000 ms)
        Retryable retryable = AnnotatedElementUtils.findMergedAnnotation(Annotated.class, Retryable.class);
        assertThat(retryable).isNotNull();
        assertThat(retryable.predicate()).isEqualTo(TransactionRetryPredicate.class);
        assertThat(retryable.maxRetries()).isEqualTo(5);
        assertThat(retryable.multiplier()).isEqualTo(1.5);
        assertThat(retryable.maxDelay()).isEqualTo(15_000L);
        // Short first delay with jitter instead of the 1000 ms default
        assertThat(retryable.delay()).isEqualTo(50L);
        assertThat(retryable.jitter()).isEqualTo(25L);
    }

    @TransactionBoundary
    static class Annotated {
    }
}
