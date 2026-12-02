package uk.gov.justice.laa.dstew.access.command.application.handler;

import jakarta.annotation.Nullable;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindApplicationDraftQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;

/** Answers draft questions by loading the Application aggregate. */
@Component
public class ApplicationDraftQueryHandler {

  /** Reads draft document metadata from committed events, independently of projections. */
  @QueryHandler
  public DraftDocumentResult handle(
      FindDraftDocumentQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    if (application == null
        || application.getApplicationId() == null
        || application.getState().getStatus() != null) {
      return new DraftDocumentResult(false, null);
    }
    if (ApplicationCommandHandlerSupport.findDraft(application).isEmpty()) {
      return new DraftDocumentResult(true, null);
    }
    var state = application.getState();
    EvidenceDocument document =
        state.getUploadedDocuments().stream()
            .filter(item -> item.documentId().equals(query.documentId()) && !item.deleted())
            .findFirst()
            .map(
                item ->
                    new EvidenceDocument(
                        item.documentId(),
                        item.documentType(),
                        state.getDraftDocumentFilenames().get(item.documentId()),
                        null,
                        item.contentType(),
                        item.size(),
                        item.uploadedAt(),
                        item.sourceService(),
                        item.checksum(),
                        item.fileSuffix()))
            .orElse(null);
    return new DraftDocumentResult(true, document);
  }

  /** Loads content directly from the events so a projection cannot resurrect erased data. */
  @QueryHandler
  public ApplicationDraftResult handle(
      FindApplicationDraftQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    return ApplicationCommandHandlerSupport.findDraft(application)
        .map(
            draft ->
                new ApplicationDraftResult(
                    query.applicationId(),
                    draft.applicationContent(),
                    application.getState().getDraftMetadata(),
                    application.getState().getDraftVersion()))
        .orElse(ApplicationDraftResult.NONE);
  }

  /** Returns whether the Application has an open draft. */
  @QueryHandler
  public boolean handle(
      ApplicationDraftExistsQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    return ApplicationCommandHandlerSupport.findDraft(application).isPresent();
  }
}
