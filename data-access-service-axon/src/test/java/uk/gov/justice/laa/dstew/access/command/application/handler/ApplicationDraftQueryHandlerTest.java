package uk.gov.justice.laa.dstew.access.command.application.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindApplicationDraftQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

class ApplicationDraftQueryHandlerTest {
  private final ApplicationDraftQueryHandler handler = new ApplicationDraftQueryHandler();

  @Test
  void existenceAndUploadAccessDistinguishOpenErasedAndSubmittedDrafts() {
    UUID applicationId = UUID.randomUUID();
    var existsQuery = new ApplicationDraftExistsQuery(applicationId);
    var accessQuery = new ApplicationDraftUploadAccessQuery(applicationId);
    var application = mock(ApplicationAggregate.class);
    var state = mock(ApplicationState.class);
    when(application.getApplicationId()).thenReturn(applicationId);
    when(application.getState()).thenReturn(state);
    when(state.getOfficeCode()).thenReturn("OFFICE-A");
    when(state.draftApplicationContent())
        .thenReturn(Optional.of(Map.of()), Optional.of(Map.of()), Optional.empty());

    assertThat(handler.handle(existsQuery, null)).isFalse();
    assertThat(handler.handle(accessQuery, null))
        .isEqualTo(new ApplicationDraftUploadAccessResult(false, null));
    assertThat(handler.handle(accessQuery, application))
        .isEqualTo(new ApplicationDraftUploadAccessResult(true, "OFFICE-A"));
    assertThat(handler.handle(existsQuery, application)).isTrue();
    assertThat(handler.handle(existsQuery, application)).isFalse();
    when(state.getStatus()).thenReturn("SUBMITTED");
    assertThat(handler.handle(existsQuery, application)).isFalse();
  }

  @Test
  void draftQueryIncludesOnlyActiveDocuments() {
    UUID applicationId = UUID.randomUUID();
    UUID active = UUID.randomUUID();
    UUID deleted = UUID.randomUUID();
    var application = mock(ApplicationAggregate.class);
    var state = mock(ApplicationState.class);
    when(application.getApplicationId()).thenReturn(applicationId);
    when(application.getState()).thenReturn(state);
    when(state.draftApplicationContent()).thenReturn(Optional.of(Map.of()));
    when(state.getDraftDocumentFilenames()).thenReturn(Map.of(active, "active.pdf"));
    when(state.getUploadedDocuments())
        .thenReturn(
            List.of(
                new DocumentMetadata(active, null, Instant.EPOCH, 1L, null, null, null, false),
                new DocumentMetadata(deleted, null, Instant.EPOCH, 1L, null, null, null, true)));

    var result = handler.handle(new FindApplicationDraftQuery(applicationId), application);
    assertThat(result.uploadedDocuments())
        .extracting(EvidenceDocument::documentId)
        .containsExactly(active);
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
