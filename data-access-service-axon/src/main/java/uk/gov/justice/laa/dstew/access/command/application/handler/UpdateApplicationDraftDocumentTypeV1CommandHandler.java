package uk.gov.justice.laa.dstew.access.command.application.handler;

import java.time.Instant;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDraftDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftDocumentTypeV1Command;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;

/** Checks the owning Application before appending a document classification change. */
@Component
public class UpdateApplicationDraftDocumentTypeV1CommandHandler {
  /** Updates only an active document on an open v1 draft. */
  @CommandHandler
  public void handle(
      UpdateApplicationDraftDocumentTypeV1Command command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      OfficeCodeWriteAccessPolicy accessPolicy,
      EventAppender events) {
    ApplicationCommandHandlerSupport.requireDraftForDocumentWrite(
        application, command.applicationId(), command.caller(), accessPolicy);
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
              Instant.now()));
    }
  }
}
