package se.cloudneutral.betting.core.aspect;

import java.lang.reflect.Method;

import javax.sql.DataSource;

import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.Signature;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import se.cloudneutral.betting.core.annotation.TransactionBoundary;
import se.cloudneutral.betting.core.annotation.TransactionPriority;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class TransactionAttributesAspectTest {
    @Mock
    private JdbcTemplate jdbcTemplate;

    @Mock
    private ProceedingJoinPoint pjp;

    private TransactionAttributesAspect aspect;

    @BeforeEach
    void setUp() throws Throwable {
        aspect = new TransactionAttributesAspect(mock(DataSource.class));
        ReflectionTestUtils.setField(aspect, "jdbcTemplate", jdbcTemplate);
        lenient().when(pjp.proceed()).thenReturn("result");
        Signature signature = mock(Signature.class);
        lenient().when(signature.toShortString()).thenReturn("Fixtures.method()");
        lenient().when(pjp.getSignature()).thenReturn(signature);
        TransactionSynchronizationManager.setActualTransactionActive(true);
    }

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
        TransactionSynchronizationManager.setCurrentTransactionReadOnly(false);
    }

    private static TransactionBoundary boundary(String method) throws NoSuchMethodException {
        Method m = Fixtures.class.getDeclaredMethod(method);
        return m.getAnnotation(TransactionBoundary.class);
    }

    private Object invoke(String method) throws Throwable {
        return aspect.doInTransaction(pjp, boundary(method));
    }

    @SuppressWarnings("unused")
    static class Fixtures {
        @TransactionBoundary
        void defaults() {
        }

        @TransactionBoundary(applicationName = "wallet")
        void applicationName() {
        }

        @TransactionBoundary(priority = TransactionPriority.HIGH)
        void highPriority() {
        }

        @TransactionBoundary(priority = TransactionPriority.LOW)
        void lowPriority() {
        }

        @TransactionBoundary(idleTimeout = "10s")
        void idleTimeout() {
        }

        @TransactionBoundary(readOnly = true)
        void readOnly() {
        }
    }

    @Test
    void requiresAnActiveTransaction() {
        TransactionSynchronizationManager.setActualTransactionActive(false);

        assertThatThrownBy(() -> invoke("defaults"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Expecting active transaction");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void defaultsIssueNoStatements() throws Throwable {
        assertThat(invoke("defaults")).isEqualTo("result");
        verifyNoInteractions(jdbcTemplate);
    }

    @Test
    void applicationNameIsSet() throws Throwable {
        invoke("applicationName");
        verify(jdbcTemplate).update("SET application_name=?", "wallet");
    }

    @Test
    void priorityIsSetFromPriorityAttribute() throws Throwable {
        // Must not issue SET TRANSACTION PRIORITY NORMAL for a HIGH priority
        invoke("highPriority");
        verify(jdbcTemplate).execute("SET TRANSACTION PRIORITY HIGH");
    }

    @Test
    void lowPriorityIsSet() throws Throwable {
        invoke("lowPriority");
        verify(jdbcTemplate).execute("SET TRANSACTION PRIORITY LOW");
    }

    @Test
    void idleTimeoutIsSet() throws Throwable {
        invoke("idleTimeout");
        verify(jdbcTemplate).update("SET idle_in_transaction_session_timeout=?", "10s");
    }

    @Test
    void readOnlyIsSet() throws Throwable {
        invoke("readOnly");
        verify(jdbcTemplate).execute("SET transaction_read_only=true");
    }

    @Test
    void annotationLookupFallsBackToDeclaringType() {
        when(pjp.getSignature().getDeclaringType()).thenReturn(TypeLevel.class);

        assertThat(TransactionAttributesAspect.findAnnotation(pjp, TransactionBoundary.class))
                .isNotNull()
                .extracting(TransactionBoundary::applicationName).isEqualTo("type-level");
    }

    @TransactionBoundary(applicationName = "type-level")
    static class TypeLevel {
    }
}
