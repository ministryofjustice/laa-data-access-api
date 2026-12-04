package uk.gov.justice.laa.dstew.access.command.application.handler;

import jakarta.annotation.Nullable;
import java.util.List;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDecider;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.util.PayloadFingerprint;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

/** Creates an Application draft with erasable event content. */
@Component
public class CreateApplicationDraftV1CommandHandler {
  /** Starts a draft without validating its incomplete business content. */
  @CommandHandler
  public long handle(
      CreateApplicationDraftV1Command command,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application,
      OfficeCodeWriteAccessPolicy accessPolicy,
      EventAppender eventAppender) {
    if (command.officeCode() == null || command.officeCode().isBlank()) {
      throw new ValidationException(List.of("officeCode is required"));
    }
    accessPolicy.requireOfficeCodeWriteAccess(command.officeCode(), command.caller());
    ApplicationCommandHandlerSupport.requireConsistentOfficeCode(
        command.officeCode(), command.applicationContent());
    ApplicationState state = application == null ? new ApplicationState() : application.getState();
    ApplicationDecider.decideStartDraft(
            state,
            new ApplicationDraftStartedEvent(
                command.applicationId(),
                command.schemaVersion(),
                PayloadFingerprint.compute(command.serialisedRequest()),
                command.occurredAt(),
                command.officeCode(),
                command.status(),
                command.laaReference(),
                command.applicationContent(),
                command.potentialDuplicates(),
                command.metadata(),
                true))
        .forEach(eventAppender::append);
    return 0L;
  }
}
