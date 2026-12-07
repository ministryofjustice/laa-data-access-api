package uk.gov.justice.laa.dstew.access.command.application.handler;

import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetails;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetailsFactory;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDecider;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftContent;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;

/** Handles submission of application drafts. */
@Component
public class SubmitApplicationDraftCommandHandler {

  /** Submits a draft, read from its events, and emits the application-created event. */
  @CommandHandler
  public UUID handle(
      SubmitApplicationDraftCommand command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      ApplicationCreationDetailsFactory detailsFactory,
      ApplicationDataStore applicationDataStore,
      EventAppender eventAppender) {
    if (application.getState().isVersionedDraft()) {
      throw new ApplicationVersionConflictException(command.applicationId(), -1);
    }
    ApplicationDraftContent draft =
        ApplicationCommandHandlerSupport.requireDraft(application, command.applicationId());
    ApplicationCreationDetails details =
        detailsFactory.prepare(
            ApplicationStatus.APPLICATION_SUBMITTED.getValue(),
            draft.laaReference(),
            draft.applicationContent(),
            application.getState().getSchemaVersion(),
            draft.potentialDuplicates());
    long applicationDataVersion = 0L;
    ApplicationDataPayload payload = ApplicationDataPayload.from(details);
    for (var filename : draft.documentFilenames().entrySet()) {
      payload = payload.withDocumentFilename(filename.getKey(), filename.getValue());
    }
    applicationDataStore.append(
        command.applicationId(), applicationDataVersion, payload, details.occurredAt());
    eventAppender.append(
        ApplicationDecider.decideSubmitDraft(
            command.applicationId(),
            applicationDataVersion,
            application.getState().getRequestFingerprint(),
            details));
    return command.applicationId();
  }
}
