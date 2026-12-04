package uk.gov.justice.laa.dstew.access.command.application;

import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.modelling.annotation.TargetEntityId;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.CallerCommand;

/** Sets the type of an active draft document. */
@Command(routingKey = "applicationId")
public record ApplicationDocumentTypeUpdateCommand(
    @TargetEntityId UUID applicationId,
    UUID documentId,
    String documentType,
    Instant occurredAt,
    AuthenticatedCaller caller)
    implements CallerCommand {}
