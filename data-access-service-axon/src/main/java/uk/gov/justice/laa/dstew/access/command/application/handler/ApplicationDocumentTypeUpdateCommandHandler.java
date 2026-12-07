package uk.gov.justice.laa.dstew.access.command.application.handler;

import java.util.List;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentTypeUpdateCommand;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.model.DocumentType;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

/** Handles document type changes on an Application draft. */
@Component
public class ApplicationDocumentTypeUpdateCommandHandler {
  /**
   * Validates and records a document type change.
   *
   * @param command the requested document type change
   * @param application the application containing the document
   * @param accessPolicy the policy used to check write access
   * @param events the event appender
   * @return the document ID
   */
  @CommandHandler
  public UUID handle(
      ApplicationDocumentTypeUpdateCommand command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      OfficeCodeWriteAccessPolicy accessPolicy,
      EventAppender events) {
    ApplicationCommandHandlerSupport.requireApplicationExists(application, command.applicationId());
    accessPolicy.requireOfficeCodeWriteAccess(application.getOfficeCode(), command.caller());
    ApplicationCommandHandlerSupport.requireApplicationDraft(application);
    ApplicationCommandHandlerSupport.requireDraft(application, command.applicationId());
    ApplicationCommandHandlerSupport.requireActiveDocument(application, command.documentId());
    try {
      DocumentType.fromValue(command.documentType());
    } catch (IllegalArgumentException exception) {
      throw new ValidationException(List.of("A valid document type is required"));
    }
    events.append(
        new ApplicationDocumentTypeUpdatedEvent(
            command.applicationId(),
            command.documentId(),
            command.documentType(),
            command.occurredAt()));
    return command.documentId();
  }
}
