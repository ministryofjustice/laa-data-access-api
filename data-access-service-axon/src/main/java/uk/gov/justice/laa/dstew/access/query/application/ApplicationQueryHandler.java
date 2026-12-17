package uk.gov.justice.laa.dstew.access.query.application;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.modelling.annotation.InjectEntity;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

/**
 * Answers single-Application reads from its aggregate, folded from its events and their content, so
 * a read straight after a committed command sees that command on any pod. List and search reads
 * stay on the projections.
 */
@Component
@RequiredArgsConstructor
public class ApplicationQueryHandler {

  private final ApplicationReadModelAssembler assembler;

  /**
   * Returns the submitted Application and its related data, or {@code null} if it does not exist,
   * is still a draft, is outside the caller's read scope, or its content has been erased.
   */
  @QueryHandler
  public @Nullable ApplicationDetailResult handle(
      FindApplicationDetailQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate aggregate) {
    return assembler
        .fromAggregate(aggregate, query.accessScope())
        .map(assembler::assembleDetail)
        .orElse(null);
  }

  /**
   * Returns the submitted Application, or {@code null} as for {@link FindApplicationDetailQuery}.
   */
  @QueryHandler
  public @Nullable ApplicationReadModel handle(
      FindApplicationByIdQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate aggregate) {
    return assembler.fromAggregate(aggregate, query.accessScope()).orElse(null);
  }

  /**
   * Returns all notes for the Application, ordered by creation time ascending, or {@code null} if
   * it does not exist or is outside the caller's read scope. A draft, or erased content, has no
   * notes.
   */
  @QueryHandler
  public @Nullable ApplicationNotesResult handle(
      FindNotesForApplicationQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate aggregate) {
    return assembler
        .visibleState(aggregate, query.accessScope())
        .map(
            state ->
                new ApplicationNotesResult(
                    state.content().map(ApplicationDataPayload::notes).orElse(List.of())))
        .orElse(null);
  }

  /**
   * Returns a live document with its filename when available, or {@code null}. Before submission
   * filenames are held with the draft; afterwards they are part of the submitted content.
   */
  @QueryHandler
  public @Nullable EvidenceDocument handle(
      FindApplicationDocumentQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate aggregate) {
    return Optional.ofNullable(aggregate)
        .map(ApplicationAggregate::getState)
        .filter(state -> state.getApplicationId() != null)
        .filter(
            state ->
                state.isSubmissionRecorded()
                    || (query.provider()
                        && state.getOfficeCode() != null
                        && query.officeCodes().contains(state.getOfficeCode().trim())))
        .flatMap(
            state ->
                findActiveDocument(state, query.documentId())
                    .map(document -> toEvidenceDocument(state, document)))
        .orElse(null);
  }

  private static Optional<DocumentMetadata> findActiveDocument(
      ApplicationState state, UUID documentId) {
    return state.getUploadedDocuments().stream()
        .filter(document -> documentId.equals(document.documentId()))
        .filter(document -> !document.deleted())
        .findFirst();
  }

  private static EvidenceDocument toEvidenceDocument(
      ApplicationState state, DocumentMetadata document) {
    return new EvidenceDocument(
        document.documentId(),
        document.documentType(),
        filenameOf(state, document.documentId()),
        null,
        document.contentType(),
        document.size(),
        document.uploadedAt(),
        document.sourceService(),
        document.checksum(),
        document.fileSuffix());
  }

  private static @Nullable String filenameOf(ApplicationState state, UUID documentId) {
    return state
        .content()
        .map(content -> content.documentFilenames().get(documentId))
        .orElseGet(() -> state.getDraftDocumentFilenames().get(documentId));
  }
}
