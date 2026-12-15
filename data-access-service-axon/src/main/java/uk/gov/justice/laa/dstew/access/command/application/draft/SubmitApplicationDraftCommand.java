package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.modelling.annotation.TargetEntityId;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.CallerCommand;

/**
 * Command that submits an in-progress Application draft, sealing its content. Carries no body: the
 * content already accumulated via the create/update draft commands is validated in full and
 * promoted to the immutable {@code application_data} store.
 */
@Command(routingKey = "applicationId")
public record SubmitApplicationDraftCommand(
    @TargetEntityId UUID applicationId, Instant occurredAt, AuthenticatedCaller caller)
    implements CallerCommand {}
