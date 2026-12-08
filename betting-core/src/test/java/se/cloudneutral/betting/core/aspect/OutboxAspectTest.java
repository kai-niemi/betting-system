package se.cloudneutral.betting.core.aspect;

import java.lang.reflect.Method;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import se.cloudneutral.betting.core.annotation.OutboxOperation;
import se.cloudneutral.betting.core.outbox.OutboxRepository;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;

@Tag("unit")
@ExtendWith(MockitoExtension.class)
class OutboxAspectTest {
    @Mock
    private OutboxRepository outboxRepository;

    @AfterEach
    void tearDown() {
        TransactionSynchronizationManager.setActualTransactionActive(false);
    }

    private static OutboxOperation operation() throws NoSuchMethodException {
        Method m = OutboxAspectTest.class.getDeclaredMethod("annotated");
        return m.getAnnotation(OutboxOperation.class);
    }

    @OutboxOperation(aggregateType = "placement")
    @SuppressWarnings("unused")
    private void annotated() {
    }

    @Test
    void withoutTransactionNothingIsWritten() {
        OutboxAspect aspect = new OutboxAspect(outboxRepository);

        assertThatThrownBy(() -> aspect.doAfterOutboxOperation("event", operation()))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("Expected existing transaction");
        verifyNoInteractions(outboxRepository);
    }

    @Test
    void withTransactionWritesOnceWithAggregateType() throws Exception {
        TransactionSynchronizationManager.setActualTransactionActive(true);
        OutboxAspect aspect = new OutboxAspect(outboxRepository);
        Object returnValue = new Object();

        aspect.doAfterOutboxOperation(returnValue, operation());

        verify(outboxRepository).writeEvent(returnValue, "placement");
        verifyNoMoreInteractions(outboxRepository);
    }
}
