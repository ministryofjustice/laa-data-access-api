package uk.gov.justice.laa.dstew.access.query.lifecycle;

import jakarta.persistence.EntityManager;
import java.util.List;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.axonframework.eventsourcing.eventstore.jpa.AggregateEventEntry;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import uk.gov.justice.laa.dstew.access.command.GenesisScoped;

/**
 * Writes any missing lifecycle stream pointers from the event store, in global order. The lifecycle
 * stream is written by a subscribing processor, which cannot replay, so this rebuilds the stream
 * after the table is cleared and closes the gap when switching from a streaming processor. Genesis
 * IDs are computed from each event's kept fields, so rows are decoded in Java. Writing is
 * idempotent, so it can run while commands are being handled.
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class LifecycleStreamBackfill {

  static final int BATCH_SIZE = 500;
  private static final int MAX_ATTEMPTS = 3;

  private final EntityManager entityManager;
  private final LifecycleStreamReader reader;
  private final LifecycleStreamProjection projection;
  private final TransactionTemplate transactionTemplate;

  /** Runs the backfill once the application has started, when enabled. */
  @Component
  @RequiredArgsConstructor
  @ConditionalOnProperty(name = "access.lifecycle-stream.backfill-on-startup", havingValue = "true")
  static class OnStartup {
    private final LifecycleStreamBackfill backfill;

    @EventListener(ApplicationReadyEvent.class)
    void run() {
      backfill.backfill();
    }
  }

  /** Writes missing pointers for every stored event and returns the number of events read. */
  public long backfill() {
    long after = -1;
    long read = 0;
    while (true) {
      List<AggregateEventEntry> batch = readBatch(after);
      if (batch.isEmpty()) {
        log.info("Lifecycle stream backfill complete: {} events read", read);
        return read;
      }
      writeWithRetry(batch);
      read += batch.size();
      after = batch.getLast().globalIndex();
    }
  }

  private List<AggregateEventEntry> readBatch(long after) {
    return entityManager
        .createQuery(
            "SELECT e FROM AggregateEventEntry e WHERE e.globalIndex > :after"
                + " ORDER BY e.globalIndex",
            AggregateEventEntry.class)
        .setParameter("after", after)
        .setMaxResults(BATCH_SIZE)
        .getResultList();
  }

  private void writeWithRetry(List<AggregateEventEntry> batch) {
    for (int attempt = 1; ; attempt++) {
      try {
        transactionTemplate.executeWithoutResult(status -> batch.forEach(this::write));
        return;
      } catch (DataIntegrityViolationException e) {
        // A live command wrote the same pointer between the existence check and the insert.
        if (attempt == MAX_ATTEMPTS) {
          throw e;
        }
      }
    }
  }

  private void write(AggregateEventEntry entry) {
    EventMessage message = reader.decode(entry);
    if (message.payload() instanceof GenesisScoped event) {
      projection.record(event, message);
    }
  }
}
