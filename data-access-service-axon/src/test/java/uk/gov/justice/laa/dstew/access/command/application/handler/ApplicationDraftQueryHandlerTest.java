package uk.gov.justice.laa.dstew.access.command.application.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccess;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindApplicationDraftQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;

class ApplicationDraftQueryHandlerTest {
  private final ApplicationDraftQueryHandler handler = new ApplicationDraftQueryHandler();

  @Test
  void draftQueryHidesMissingDraftAndDraftOwnedByAnotherOffice() {
    UUID applicationId = UUID.randomUUID();
    var query =
        new FindApplicationDraftQuery(
            applicationId, new OfficeCodeReadAccessScope(Set.of("1A001B")));
    ApplicationAggregate application = mock(ApplicationAggregate.class);
    ApplicationState state = mock(ApplicationState.class);
    when(application.getState()).thenReturn(state);
    when(state.getOfficeCode()).thenReturn("3C003D");

    assertThat(handler.handle(query, null)).isEqualTo(ApplicationDraftResult.NONE);
    assertThat(handler.handle(query, application)).isEqualTo(ApplicationDraftResult.NONE);
  }

  @Test
  void draftQueryReturnsUploadedDocumentsAndNullableDraftFilenames() {
    UUID applicationId = UUID.randomUUID();
    UUID activeId = UUID.randomUUID();
    UUID erasedId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T15:10:27.430Z");
    Map<UUID, String> filenames = new java.util.LinkedHashMap<>();
    filenames.put(activeId, "evidence.pdf");
    filenames.put(erasedId, null);
    DocumentMetadata activeDoc =
        new DocumentMetadata(
            activeId,
            "GATEWAY_EVIDENCE",
            uploadedAt,
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            false,
            ".pdf");
    DocumentMetadata erasedDoc =
        new DocumentMetadata(
            erasedId,
            null,
            uploadedAt.plusSeconds(1),
            14L,
            "application/pdf",
            "checksum-2",
            "CIVIL_APPLY",
            false,
            null);
    ApplicationAggregate application = mock(ApplicationAggregate.class);
    ApplicationState state = mock(ApplicationState.class);
    when(application.getApplicationId()).thenReturn(applicationId);
    when(application.getState()).thenReturn(state);
    when(state.isSubmissionRecorded()).thenReturn(false);
    when(state.isVersionedDraft()).thenReturn(true);
    when(state.getOfficeCode()).thenReturn("1A001B");
    when(state.draftApplicationContent()).thenReturn(Optional.of(Map.of("step", "docs")));
    when(state.getDraftStash()).thenReturn(Map.of("cursor", 1));
    when(state.getApplicationVersion()).thenReturn(3L);
    when(state.getUploadedDocuments()).thenReturn(List.of(activeDoc, erasedDoc));
    when(state.getDraftDocumentFilenames()).thenReturn(filenames);

    var query =
        new FindApplicationDraftQuery(
            applicationId, new OfficeCodeReadAccessScope(Set.of("1A001B")), true);
    ApplicationDraftResult result = handler.handle(query, application);

    assertThat(result.applicationId()).isEqualTo(applicationId);
    assertThat(result.version()).isEqualTo(3L);
    assertThat(result.uploadedDocuments()).containsExactly(activeDoc, erasedDoc);
    assertThat(result.documentFilenames()).containsEntry(activeId, "evidence.pdf");
    assertThat(result.documentFilenames()).containsEntry(erasedId, null);
  }

  @Test
  void uploadAccessTreatsErasedDraftAsUnavailable() {
    var query = new ApplicationDraftUploadAccessQuery(UUID.randomUUID());
    ApplicationAggregate application = mock(ApplicationAggregate.class);
    ApplicationState state = mock(ApplicationState.class);
    when(application.getApplicationId()).thenReturn(query.applicationId());
    when(application.getState()).thenReturn(state);
    when(state.draftApplicationContent()).thenReturn(Optional.empty());

    assertThat(handler.handle(query, application))
        .isEqualTo(new ApplicationDraftUploadAccess(false, null));
  }

  @Test
  void draftDocumentQueryDistinguishesMissingSubmittedAndErasedDrafts() {
    UUID applicationId = UUID.randomUUID();
    var query = new FindDraftDocumentQuery(applicationId, UUID.randomUUID());
    ApplicationAggregate application = mock(ApplicationAggregate.class);
    ApplicationState state = mock(ApplicationState.class);

    assertThat(handler.handle(query, null)).isEqualTo(new DraftDocumentResult(false, null));
    assertThat(handler.handle(query, application)).isEqualTo(new DraftDocumentResult(false, null));

    when(application.getApplicationId()).thenReturn(applicationId);
    when(application.getState()).thenReturn(state);
    when(state.getStatus()).thenReturn("SUBMITTED", (String) null);
    assertThat(handler.handle(query, application)).isEqualTo(new DraftDocumentResult(false, null));

    when(state.draftApplicationContent()).thenReturn(Optional.empty());
    assertThat(handler.handle(query, application)).isEqualTo(new DraftDocumentResult(true, null));
  }

  @Test
  void draftDocumentQueryExcludesDeletedAndOtherDocuments() {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    ApplicationAggregate application = mock(ApplicationAggregate.class);
    ApplicationState state = mock(ApplicationState.class);
    when(application.getApplicationId()).thenReturn(applicationId);
    when(application.getState()).thenReturn(state);
    when(state.draftApplicationContent()).thenReturn(Optional.of(Map.of()));
    when(state.getUploadedDocuments())
        .thenReturn(
            List.of(
                new DocumentMetadata(
                    UUID.randomUUID(), null, Instant.now(), 12L, null, null, null, false, null),
                new DocumentMetadata(
                    documentId, null, Instant.now(), 12L, null, null, null, true, null)));

    assertThat(handler.handle(new FindDraftDocumentQuery(applicationId, documentId), application))
        .isEqualTo(new DraftDocumentResult(true, null));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = ".PDF")
  void draftDocumentQueryHydratesAllMetadataIncludingHistoricalSuffix(String suffix) {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T15:10:27.430Z");
    ApplicationAggregate application = mock(ApplicationAggregate.class);
    ApplicationState state = mock(ApplicationState.class);
    when(application.getApplicationId()).thenReturn(applicationId);
    when(application.getState()).thenReturn(state);
    when(state.draftApplicationContent()).thenReturn(Optional.of(Map.of()));
    when(state.getDraftDocumentFilenames()).thenReturn(Map.of(documentId, "evidence.pdf"));
    when(state.getUploadedDocuments())
        .thenReturn(
            List.of(
                new DocumentMetadata(
                    documentId,
                    "GATEWAY_EVIDENCE",
                    uploadedAt,
                    12L,
                    "application/pdf",
                    "checksum",
                    "CIVIL_APPLY",
                    false,
                    suffix)));

    var result = handler.handle(new FindDraftDocumentQuery(applicationId, documentId), application);
    assertThat(result)
        .isEqualTo(
            new DraftDocumentResult(
                true,
                new EvidenceDocument(
                    documentId,
                    "GATEWAY_EVIDENCE",
                    "evidence.pdf",
                    null,
                    "application/pdf",
                    12L,
                    uploadedAt,
                    "CIVIL_APPLY",
                    "checksum",
                    suffix)));
    assertThat(result.toString()).contains("openDraft=true").doesNotContain("evidence.pdf");
  }
}
