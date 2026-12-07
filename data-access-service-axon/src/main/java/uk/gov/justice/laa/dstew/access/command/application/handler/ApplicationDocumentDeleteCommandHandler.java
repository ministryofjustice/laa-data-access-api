package uk.gov.justice.laa.dstew.access.command.application.handler;

import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentDeleteCommand;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentDeletedEvent;
import uk.gov.justice.laa.dstew.access.command.application.document.DeletedApplicationDocument;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;

/** Records logical deletion before external storage is touched. */
@Component
public class ApplicationDocumentDeleteCommandHandler {
  /**
   * Records the logical deletion of an application document.
   *
   * @param command the requested document deletion
   * @param application the application containing the document
   * @param accessPolicy the policy used to check write access
   * @param events the event appender
   * @return the deleted document metadata and original filename
   */
  @CommandHandler
  public DeletedApplicationDocument handle(
      ApplicationDocumentDeleteCommand command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      OfficeCodeWriteAccessPolicy accessPolicy,
      EventAppender events) {
    ApplicationCommandHandlerSupport.requireApplicationExists(application, command.applicationId());
    accessPolicy.requireOfficeCodeWriteAccess(application.getOfficeCode(), command.caller());
    ApplicationCommandHandlerSupport.requireApplicationDraft(application);
    ApplicationCommandHandlerSupport.requireDraft(application, command.applicationId());
    var document =
        ApplicationCommandHandlerSupport.requireActiveDocument(application, command.documentId());
    String filename = application.getState().getDraftDocumentFilenames().get(command.documentId());
    events.append(
        new ApplicationDocumentDeletedEvent(
            command.applicationId(), command.documentId(), command.occurredAt()));
    return new DeletedApplicationDocument(document, filename);
  }
}
