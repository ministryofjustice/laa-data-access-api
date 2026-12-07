package uk.gov.justice.laa.dstew.access.command;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.sql.SQLException;
import org.axonframework.eventsourcing.eventstore.AppendEventsTransactionRejectedException;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.modelling.ConcurrencyException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import uk.gov.justice.laa.dstew.access.exception.ConcurrentWriteConflictException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;

class RetryingCommandDispatcherTest {

  private CommandGateway commandGateway;
  private RetryingCommandDispatcher dispatcher;
  private final Object command = new Object();

  @BeforeEach
  void setUp() {
    commandGateway = mock(CommandGateway.class);
    dispatcher = new RetryingCommandDispatcher(commandGateway);
  }

  @Test
  void givenSuccessfulDispatch_whenDispatch_thenSendsOnce() {
    dispatcher.dispatch(command);

    verify(commandGateway, times(1)).sendAndWait(command);
  }

  @Test
  void givenConcurrencyException_whenDispatch_thenRetriesOnce() {
    when(commandGateway.sendAndWait(command))
        .thenThrow(new ConcurrencyException("concurrent write"))
        .thenReturn(null);

    dispatcher.dispatch(command);

    verify(commandGateway, times(2)).sendAndWait(command);
  }

  @Test
  void givenOptimisticLockingFailure_whenDispatch_thenRetriesOnce() {
    OptimisticLockingFailureException failure =
        new OptimisticLockingFailureException("stale draft version");
    when(commandGateway.sendAndWait(command)).thenThrow(failure).thenReturn(null);

    dispatcher.dispatch(command);

    verify(commandGateway, times(2)).sendAndWait(command);
  }

  @Test
  void givenNestedOptimisticLockingFailure_whenDispatch_thenRetriesOnce() {
    OptimisticLockingFailureException failure =
        new OptimisticLockingFailureException("stale draft version");
    when(commandGateway.sendAndWait(command))
        .thenThrow(new RuntimeException("command failed", failure))
        .thenReturn(null);

    dispatcher.dispatch(command);

    verify(commandGateway, times(2)).sendAndWait(command);
  }

  @Test
  void givenUniqueConstraintViolation_whenDispatch_thenRetriesOnce() {
    when(commandGateway.sendAndWait(command))
        .thenThrow(
            new DataIntegrityViolationException(
                "duplicate key", new SQLException("duplicate key value", "23505")))
        .thenReturn(null);

    dispatcher.dispatch(command);

    verify(commandGateway, times(2)).sendAndWait(command);
  }

  @Test
  void givenNestedLockAcquisitionFailure_whenDispatch_thenRetriesOnce() {
    when(commandGateway.sendAndWait(command))
        .thenThrow(
            new RuntimeException(
                "command failed", new CannotAcquireLockException("could not obtain lock")))
        .thenReturn(null);

    dispatcher.dispatch(command);

    verify(commandGateway, times(2)).sendAndWait(command);
  }

  @Test
  void givenDeadlockSqlState_whenDispatch_thenRetriesOnce() {
    when(commandGateway.sendAndWait(command))
        .thenThrow(
            new RuntimeException("append failed", new SQLException("deadlock detected", "40P01")))
        .thenReturn(null);

    dispatcher.dispatch(command);

    verify(commandGateway, times(2)).sendAndWait(command);
  }

  @Test
  void givenOtherDataIntegrityViolation_whenDispatch_thenPropagatesWithoutRetry() {
    DataIntegrityViolationException failure =
        new DataIntegrityViolationException(
            "foreign key violation", new SQLException("missing reference", "23503"));
    when(commandGateway.sendAndWait(command)).thenThrow(failure);

    assertThatThrownBy(() -> dispatcher.dispatch(command)).isSameAs(failure);
    verify(commandGateway, times(1)).sendAndWait(command);
  }

  @Test
  void givenNonRetryableException_whenDispatch_thenPropagatesWithoutRetry() {
    ResourceNotFoundException failure = new ResourceNotFoundException("not found");
    when(commandGateway.sendAndWait(command)).thenThrow(failure);

    assertThatThrownBy(() -> dispatcher.dispatch(command)).isSameAs(failure);
    verify(commandGateway, times(1)).sendAndWait(command);
  }

  @Test
  void givenConcurrentWriteRetryAlsoFails_whenDispatch_thenThrowsConflictCausedBySecondFailure() {
    OptimisticLockingFailureException first =
        new OptimisticLockingFailureException("first stale draft version");
    AppendEventsTransactionRejectedException retry =
        new AppendEventsTransactionRejectedException("second concurrent append");
    when(commandGateway.sendAndWait(command)).thenThrow(first).thenThrow(retry);

    assertThatThrownBy(() -> dispatcher.dispatch(command))
        .isInstanceOf(ConcurrentWriteConflictException.class)
        .hasCause(retry)
        .satisfies(
            failure -> {
              assertThat(failure.getCause().getSuppressed()).containsExactly(first);
              assertThat(RetryingCommandDispatcher.isRetryableConcurrentWrite(failure)).isTrue();
            });
    verify(commandGateway, times(2)).sendAndWait(command);
  }

  @Test
  void givenNestedDispatcherAlreadyRaisedConflict_whenRetryFails_thenRethrowsItUnwrapped() {
    ConcurrentWriteConflictException inner =
        new ConcurrentWriteConflictException(new ConcurrencyException("inner"));
    when(commandGateway.sendAndWait(command))
        .thenThrow(new ConcurrencyException("first"))
        .thenThrow(inner);

    assertThatThrownBy(() -> dispatcher.dispatch(command)).isSameAs(inner);
  }

  @Test
  void givenRetryAlsoFails_whenDispatch_thenRethrowsWithOriginalSuppressed() {
    ConcurrencyException first = new ConcurrencyException("first");
    ResourceNotFoundException retry = new ResourceNotFoundException("retry failure");
    when(commandGateway.sendAndWait(command)).thenThrow(first).thenThrow(retry);

    assertThatThrownBy(() -> dispatcher.dispatch(command))
        .isInstanceOf(ResourceNotFoundException.class)
        .satisfies(e -> assertThat(e.getSuppressed()).contains(first));
  }
}
