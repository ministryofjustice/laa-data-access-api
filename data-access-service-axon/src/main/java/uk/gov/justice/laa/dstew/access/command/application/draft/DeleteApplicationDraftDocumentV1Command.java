package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.modelling.annotation.TargetEntityId;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.CallerCommand;

/** Removes a document from a v1 Application draft. */
@Command(routingKey = "applicationId")
public record DeleteApplicationDraftDocumentV1Command(
    @TargetEntityId UUID applicationId,
    UUID documentId,
    Instant occurredAt,
    AuthenticatedCaller caller)
    implements CallerCommand {}
