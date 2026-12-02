package uk.gov.justice.laa.dstew.access.query.application.priorauthority;

import jakarta.annotation.Nullable;
import java.util.Optional;
import java.util.UUID;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityAggregate;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityState;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.data.PriorAuthorityDataPayload;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityResult;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

/**
 * Answers single Prior Authority reads from its aggregate, folded from its events and their
 * content, so a read straight after a committed command sees that command on any pod.
 */
@Component
public class PriorAuthorityQueryHandler {

  /**
   * Returns the Prior Authority with its content, or {@code null} if it does not exist, its office
   * is outside the caller's read scope, or its content has been erased.
   */
  @Nullable
  @QueryHandler
  public PriorAuthorityResult handle(
      FindPriorAuthorityByPriorAuthorityIdQuery query,
      @InjectEntity(idProperty = "priorAuthorityId") @Nullable PriorAuthorityAggregate aggregate) {
    return state(aggregate)
        .filter(state -> query.accessScope().permitsOfficeCode(state.getOfficeCode()))
        .flatMap(
            state ->
                state.currentPayload().map(payload -> PriorAuthorityResult.from(state, payload)))
        .orElse(null);
  }

  /** Returns an owned, active document with its filename when available, or {@code null}. */
  @Nullable
  @QueryHandler
  public EvidenceDocument handle(
      FindPriorAuthorityDocumentQuery query,
      @InjectEntity(idProperty = "priorAuthorityId") @Nullable PriorAuthorityAggregate aggregate) {
    return state(aggregate)
        .flatMap(
            state ->
                findActiveDocument(state, query.documentId())
                    .map(document -> toEvidenceDocument(state, document)))
        .orElse(null);
  }

  private static Optional<DocumentMetadata> findActiveDocument(
      PriorAuthorityState state, UUID documentId) {
    return state.getUploadedDocuments().stream()
        .filter(document -> documentId.equals(document.documentId()))
        .filter(document -> !document.deleted())
        .findFirst();
  }

  private static EvidenceDocument toEvidenceDocument(
      PriorAuthorityState state, DocumentMetadata document) {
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

  @Nullable
  private static String filenameOf(PriorAuthorityState state, UUID documentId) {
    return state
        .currentPayload()
        .map(PriorAuthorityDataPayload::documentFilenames)
        .map(filenames -> filenames.get(documentId))
        .orElse(null);
  }

  private static Optional<PriorAuthorityState> state(@Nullable PriorAuthorityAggregate aggregate) {
    return Optional.ofNullable(aggregate)
        .map(PriorAuthorityAggregate::getState)
        .filter(state -> state.getPriorAuthorityId() != null);
  }
}
