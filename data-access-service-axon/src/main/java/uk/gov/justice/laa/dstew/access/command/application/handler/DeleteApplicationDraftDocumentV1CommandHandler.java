package uk.gov.justice.laa.dstew.access.command.application.handler;

import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDraftDocumentDeletedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.DeleteApplicationDraftDocumentV1Command;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.ApplicationDocumentMapper;
import uk.gov.justice.laa.dstew.access.exception.ApplicationDraftSubmittedConflictException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;

/** Deletes draft evidence using authoritative Application state. */
@Component
public class DeleteApplicationDraftDocumentV1CommandHandler {
  /** Returns the deleted document for a newly accepted deletion, or null for a repeat. */
  @CommandHandler
  public @Nullable EvidenceDocument handle(
      DeleteApplicationDraftDocumentV1Command command,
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
    var draft = ApplicationCommandHandlerSupport.requireDraft(application, command.applicationId());
    var document =
        application.getState().getUploadedDocuments().stream()
            .filter(item -> item.documentId().equals(command.documentId()))
            .findFirst()
            .orElseThrow(
                () ->
                    new ResourceNotFoundException(
                        "Document %s not found for Application %s"
                            .formatted(command.documentId(), command.applicationId())));
    if (document.deleted()) {
      return null;
    }
    var evidence =
        ApplicationDocumentMapper.toEvidenceDocument(
            document, draft.documentFilenames().get(command.documentId()));
    events.append(
        new ApplicationDraftDocumentDeletedEvent(
            command.applicationId(), command.documentId(), command.occurredAt()));
    return evidence;
  }
}
