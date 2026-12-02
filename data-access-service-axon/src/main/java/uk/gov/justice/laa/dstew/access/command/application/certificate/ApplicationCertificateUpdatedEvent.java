package uk.gov.justice.laa.dstew.access.command.application.certificate;

import java.time.Instant;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.axonframework.eventsourcing.annotation.EventTag;
import org.axonframework.messaging.eventhandling.annotation.Event;
import org.jspecify.annotations.Nullable;
import uk.gov.justice.laa.dstew.access.command.GenesisScoped;
import uk.gov.justice.laa.dstew.access.eventcontent.RedactedEventString;
import uk.gov.justice.laa.dstew.access.eventcontent.RetainedField;

/** Records a certificate replacement; the submitted certificate is erasable event content. */
@Event(namespace = "access", name = "ApplicationCertificateUpdated")
public record ApplicationCertificateUpdatedEvent(
    @RetainedField @EventTag(key = "ApplicationAggregate") UUID applicationId,
    @RetainedField long applicationDataVersion,
    @RetainedField Instant occurredAt,
    @Nullable Map<String, Object> certificate)
    implements GenesisScoped {

  /** Copies the certificate while preserving JSON null values and property order. */
  public ApplicationCertificateUpdatedEvent {
    certificate =
        certificate == null ? null : Collections.unmodifiableMap(new LinkedHashMap<>(certificate));
  }

  @Override
  public Set<UUID> genesisIds() {
    return GenesisScoped.ids(applicationId);
  }

  @Override
  public String toString() {
    return RedactedEventString.of(this);
  }
}
