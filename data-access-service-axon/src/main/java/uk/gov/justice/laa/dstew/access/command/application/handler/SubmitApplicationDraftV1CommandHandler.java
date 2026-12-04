package uk.gov.justice.laa.dstew.access.command.application.handler;

import java.util.ArrayList;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetailsFactory;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDecider;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftContent;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.validation.JsonSchemaValidator;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

/** Validates and submits a versioned draft. */
@Component
public class SubmitApplicationDraftV1CommandHandler {
  /** Submits the last-read version or accepts a retry of the submitted version. */
  @CommandHandler
  public UUID handle(
      SubmitApplicationDraftV1Command command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      ApplicationCreationDetailsFactory detailsFactory,
      JsonSchemaValidator validator,
      OfficeCodeWriteAccessPolicy accessPolicy,
      ApplicationDataStore applicationDataStore,
      EventAppender events) {
    ApplicationCommandHandlerSupport.requireApplicationExists(application, command.applicationId());
    var state = application.getState();
    accessPolicy.requireOfficeCodeWriteAccess(state.getOfficeCode(), command.caller());
    if (!state.isVersionedDraft()
        || command.version() == null
        || command.version() != state.getApplicationVersion()) {
      throw new ApplicationVersionConflictException(
          command.applicationId(), state.getApplicationVersion());
    }
    if (state.isSubmissionRecorded()) {
      ApplicationCommandHandlerSupport.requireContentNotErased(application);
      return command.applicationId();
    }
    ApplicationDraftContent draft =
        ApplicationCommandHandlerSupport.requireDraft(application, command.applicationId());
    ApplicationCommandHandlerSupport.requireConsistentOfficeCode(
        state.getOfficeCode(), draft.applicationContent());
    validator.validate(
        draft.applicationContent(), "BaseCivilApplication.json", state.getSchemaVersion());
    var errors = new ArrayList<String>();
    if (draft.laaReference() == null || draft.laaReference().isBlank()) {
      errors.add("laaReference is required");
    }
    if (state.getUploadedDocuments().stream()
        .anyMatch(
            document ->
                !document.deleted()
                    && (document.documentType() == null || document.documentType().isBlank()))) {
      errors.add("Every active document must have a document type");
    }
    if (!errors.isEmpty()) {
      throw new ValidationException(errors);
    }
    var details =
        detailsFactory.prepare(
            ApplicationStatus.APPLICATION_SUBMITTED.getValue(),
            draft.laaReference(),
            draft.applicationContent(),
            state.getSchemaVersion(),
            draft.potentialDuplicates());
    ApplicationDataPayload payload = ApplicationDataPayload.from(details);
    for (var filename : draft.documentFilenames().entrySet()) {
      payload = payload.withDocumentFilename(filename.getKey(), filename.getValue());
    }
    applicationDataStore.append(command.applicationId(), 0L, payload, details.occurredAt());
    events.append(
        ApplicationDecider.decideSubmitDraft(
            command.applicationId(),
            0L,
            state.getRequestFingerprint(),
            details,
            state.getApplicationVersion()));
    return command.applicationId();
  }
}
