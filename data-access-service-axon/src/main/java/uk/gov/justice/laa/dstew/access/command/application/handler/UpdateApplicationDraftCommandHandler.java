package uk.gov.justice.laa.dstew.access.command.application.handler;

import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftReplacedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;

/** Replaces an open draft using its last-read version. */
@Component
public class UpdateApplicationDraftCommandHandler {
  /** Applies a replacement only if the caller's version still matches the open draft. */
  @CommandHandler
  public long handle(
      UpdateApplicationDraftCommand command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      EventAppender events) {
    if (application.getState().isVersionedDraft()
        && application.getState().isSubmissionRecorded()) {
      throw new ApplicationVersionConflictException(
          command.applicationId(), application.getState().getDraftVersion());
    }
    ApplicationCommandHandlerSupport.requireDraft(application, command.applicationId());
    long version = application.getState().getDraftVersion();
    if (!application.getState().isVersionedDraft()
        || command.draftVersion() == null
        || command.draftVersion() != version) {
      throw new ApplicationVersionConflictException(command.applicationId(), version);
    }
    long nextVersion = Math.addExact(version, 1);
    events.append(
        new ApplicationDraftReplacedEvent(
            command.applicationId(),
            command.occurredAt(),
            nextVersion,
            ApplicationCommandHandlerSupport.officeCode(command.applicationContent()),
            command.status(),
            command.laaReference(),
            command.applicationContent(),
            command.potentialDuplicates(),
            command.metadata()));
    return nextVersion;
  }
}
