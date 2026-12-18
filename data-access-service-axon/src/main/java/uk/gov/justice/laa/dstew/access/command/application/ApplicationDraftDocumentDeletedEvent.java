package uk.gov.justice.laa.dstew.access.command.application;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.messaging.eventhandling.annotation.Event;
import uk.gov.justice.laa.dstew.access.command.GenesisScoped;
import uk.gov.justice.laa.dstew.access.eventcontent.RetainedField;

/** Records removal from draft evidence, not erasure of the stored bytes. */
@Event(namespace = "access", name = "ApplicationDraftDocumentDeleted")
public record ApplicationDraftDocumentDeletedEvent(
    @RetainedField @EventTag(key = "ApplicationAggregate") UUID applicationId,
    @RetainedField UUID documentId,
    @RetainedField Instant occurredAt)
    implements GenesisScoped {
  @Override
  public Set<UUID> genesisIds() {
    return GenesisScoped.ids(applicationId);
  }
}
