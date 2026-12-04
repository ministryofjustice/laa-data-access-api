package uk.gov.justice.laa.dstew.access.command.application;

import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.modelling.annotation.TargetEntityId;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.CallerCommand;

/** Removes an active Application draft document. */
@Command(routingKey = "applicationId")
public record ApplicationDocumentDeleteCommand(
    @TargetEntityId UUID applicationId,
    UUID documentId,
    Instant occurredAt,
    AuthenticatedCaller caller)
    implements CallerCommand {}
