package uk.gov.justice.laa.dstew.access.command.application.handler;

import jakarta.annotation.Nullable;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccess;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindApplicationDraftQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.ApplicationDocumentMapper;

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
      return new DraftDocumentResult(true, null, application.getState().getOfficeCode());
    }
    var state = application.getState();
    EvidenceDocument document =
        state.getUploadedDocuments().stream()
            .filter(item -> item.documentId().equals(query.documentId()) && !item.deleted())
            .findFirst()
            .map(
                item ->
                    ApplicationDocumentMapper.toEvidenceDocument(
                        item, state.getDraftDocumentFilenames().get(item.documentId())))
            .orElse(null);
    return new DraftDocumentResult(true, document, state.getOfficeCode());
  }

  /** Loads content directly from the events so a projection cannot resurrect erased data. */
  @QueryHandler
  public ApplicationDraftResult handle(
      FindApplicationDraftQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    if (application == null) {
      return ApplicationDraftResult.NONE;
    }
    if (application.getState().isSubmissionRecorded()
        || (query.versionedOnly() && !application.getState().isVersionedDraft())) {
      return ApplicationDraftResult.NONE;
    }
    String officeCode = application.getState().getOfficeCode();
    if (officeCode == null || !query.accessScope().permitsOfficeCode(officeCode.trim())) {
      return ApplicationDraftResult.NONE;
    }
    var state = application.getState();
    return ApplicationCommandHandlerSupport.findDraft(application)
        .map(
            draft ->
                new ApplicationDraftResult(
                    query.applicationId(),
                    draft.applicationContent(),
                    state.getDraftStash(),
                    state.getApplicationVersion(),
                    state.getUploadedDocuments() == null
                        ? List.of()
                        : List.copyOf(state.getUploadedDocuments()),
                    copyFilenames(state.getDraftDocumentFilenames())))
        .orElse(ApplicationDraftResult.NONE);
  }

  /** Returns whether the Application has an open draft. */
  @QueryHandler
  public boolean handle(
      ApplicationDraftExistsQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    return ApplicationCommandHandlerSupport.findDraft(application).isPresent();
  }

  /** Returns open-draft status and owning office directly from the Application aggregate. */
  @QueryHandler
  public ApplicationDraftUploadAccess handle(
      ApplicationDraftUploadAccessQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    if (ApplicationCommandHandlerSupport.findDraft(application).isEmpty()) {
      return new ApplicationDraftUploadAccess(false, null);
    }
    return new ApplicationDraftUploadAccess(true, application.getOfficeCode());
  }

  private static Map<UUID, @org.jspecify.annotations.Nullable String> copyFilenames(
      @Nullable Map<UUID, @org.jspecify.annotations.Nullable String> filenames) {
    if (filenames == null || filenames.isEmpty()) {
      return Map.of();
    }
    return Collections.unmodifiableMap(new LinkedHashMap<>(filenames));
  }
}
