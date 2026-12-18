package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.modelling.annotation.TargetEntityId;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Changes the classification of an attached document on a v1 Application draft. */
@Command(routingKey = "applicationId")
public record UpdateApplicationDraftDocumentTypeV1Command(
    @TargetEntityId UUID applicationId,
    UUID documentId,
    String documentType,
    Instant occurredAt,
    AuthenticatedCaller caller) {}
