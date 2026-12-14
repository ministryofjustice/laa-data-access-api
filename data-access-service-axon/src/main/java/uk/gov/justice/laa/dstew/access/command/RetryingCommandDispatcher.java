package uk.gov.justice.laa.dstew.access.command;

import java.sql.SQLException;
import java.util.Set;
import java.util.function.Supplier;
import org.axonframework.eventsourcing.eventstore.AppendEventsTransactionRejectedException;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.modelling.ConcurrencyException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.exception.ConcurrentWriteConflictException;

/**
 * Wraps Axon's {@link CommandGateway} with a single retry on concurrent-write and lock failures.
 *
 * <p>Retries once when a {@link ConcurrencyException}, {@link
 * AppendEventsTransactionRejectedException}, {@link OptimisticLockingFailureException}, {@link
 * PessimisticLockingFailureException}, a PostgreSQL deadlock ({@code 40P01}) or lock-not-available
 * ({@code 55P03}) SQL state, or a unique-constraint {@link DataIntegrityViolationException} (SQL
 * state {@code 23505}) is thrown. All but the unique-constraint failure are also recognised when
 * nested in a runtime exception. All other exceptions are propagated immediately. If the retry
 * fails with another such failure, a {@link ConcurrentWriteConflictException} (HTTP 409) is thrown
 * with that failure as its cause; any other retry failure is propagated unchanged.
 *
 * <p>A database failure aborts the surrounding PostgreSQL transaction, so callers that hold a
 * transaction must use {@link #dispatch(Supplier)} and start a new transaction inside the supplier.
 */
@Component
public class RetryingCommandDispatcher {

  private static final String UNIQUE_CONSTRAINT_VIOLATION = "23505";
  private static final Set<String> LOCK_FAILURE_SQL_STATES = Set.of("40P01", "55P03");

  private final CommandGateway commandGateway;

  public RetryingCommandDispatcher(CommandGateway commandGateway) {
    this.commandGateway = commandGateway;
  }

  /** Dispatches the command, retrying once on concurrent-write failures. */
  public void dispatch(Object command) {
    dispatch(() -> commandGateway.sendAndWait(command));
  }

  /**
   * Dispatches the command and returns its response, retrying once on concurrent-write failures.
   */
  public <R> R dispatch(Object command, Class<R> responseType) {
    return dispatch(() -> commandGateway.sendAndWait(command, responseType));
  }

  /**
   * Executes one retryable operation, allowing callers to scope a complete attempt (including
   * transaction setup) inside the retry boundary.
   */
  public <R> R dispatch(Supplier<R> dispatch) {
    try {
      return dispatch.get();
    } catch (RuntimeException first) {
      if (!isRetryableConcurrentWrite(first)) {
        throw first;
      }
      try {
        return dispatch.get();
      } catch (RuntimeException retry) {
        retry.addSuppressed(first);
        if (retry instanceof ConcurrentWriteConflictException
            || !isRetryableConcurrentWrite(retry)) {
          throw retry;
        }
        throw new ConcurrentWriteConflictException(retry);
      }
    }
  }

  /** Returns whether {@code exception} is a concurrent-write or lock failure worth one retry. */
  public static boolean isRetryableConcurrentWrite(Throwable exception) {
    return hasCause(exception, ConcurrencyException.class)
        || hasCause(exception, AppendEventsTransactionRejectedException.class)
        || hasCause(exception, OptimisticLockingFailureException.class)
        || hasCause(exception, PessimisticLockingFailureException.class)
        || hasSqlState(exception, LOCK_FAILURE_SQL_STATES)
        || exception instanceof DataIntegrityViolationException
            && hasSqlState(exception, Set.of(UNIQUE_CONSTRAINT_VIOLATION));
  }

  private static boolean hasCause(Throwable exception, Class<? extends Throwable> causeType) {
    Throwable cause = exception;
    while (cause != null) {
      if (causeType.isInstance(cause)) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }

  private static boolean hasSqlState(Throwable exception, Set<String> sqlStates) {
    Throwable cause = exception;
    while (cause != null) {
      if (cause instanceof SQLException sqlException
          && sqlStates.contains(sqlException.getSQLState())) {
        return true;
      }
      cause = cause.getCause();
    }
    return false;
  }
}
