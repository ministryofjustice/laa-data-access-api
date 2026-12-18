package uk.gov.justice.laa.dstew.access.command.application.handler;

import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDraftDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftDocumentTypeV1Command;
import uk.gov.justice.laa.dstew.access.exception.ApplicationDraftSubmittedConflictException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;

/** Checks the owning Application before appending a document classification change. */
@Component
public class UpdateApplicationDraftDocumentTypeV1CommandHandler {
  /** Updates only an active document on an open v1 draft. */
  @CommandHandler
  public String handle(
      UpdateApplicationDraftDocumentTypeV1Command command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      OfficeCodeWriteAccessPolicy accessPolicy,
      EventAppender events) {
    ApplicationCommandHandlerSupport.requireApplicationExists(application, command.applicationId());
    var state = application.getState();
    accessPolicy.requireProviderOfficeCodeWriteAccess(state.getOfficeCode(), command.caller());
    if (!state.isVersionedDraft()) {
      throw new ResourceNotFoundException(
          "No application draft found with Application ID: " + command.applicationId());
    }
    if (state.isSubmissionRecorded()) {
      throw new ApplicationDraftSubmittedConflictException(command.applicationId());
    }
    ApplicationCommandHandlerSupport.requireDraft(application, command.applicationId());
    var document =
        application.getState().getUploadedDocuments().stream()
            .filter(item -> item.documentId().equals(command.documentId()) && !item.deleted())
            .findFirst()
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "No document found with ID: %s for application: %s"
                            .formatted(command.documentId(), command.applicationId())));
    if (!command.documentType().equals(document.documentType())) {
      events.append(
          new ApplicationDraftDocumentTypeUpdatedEvent(
              command.applicationId(),
              command.documentId(),
              command.documentType(),
              command.occurredAt()));
      return command.documentType();
    }
    return document.documentType();
  }
}
