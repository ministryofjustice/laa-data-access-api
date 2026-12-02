package uk.gov.justice.laa.dstew.access.command.application.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

class ApplicationDraftQueryHandlerTest {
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

    assertThat(
            new ApplicationDraftQueryHandler()
                .handle(new FindDraftDocumentQuery(applicationId, documentId), application))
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
  }
}
