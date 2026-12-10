package uk.gov.justice.laa.dstew.access.usecase.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.Resource;
import org.springframework.security.access.AccessDeniedException;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationDocumentQuery;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.EvidenceDocumentDownload;
import uk.gov.justice.laa.dstew.access.security.EffectiveAuthorizationProvider;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;

@ExtendWith(MockitoExtension.class)
class DownloadApplicationDocumentUseCaseTest {

  private static final UUID APPLICATION_ID = UUID.randomUUID();
  private static final UUID DOCUMENT_ID = UUID.randomUUID();

  @Mock private QueryGateway queryGateway;
  @Mock private SdsService sdsService;
  @Mock private EffectiveAuthorizationProvider authorization;

  @InjectMocks private DownloadApplicationDocumentUseCase useCase;

  @Test
  void givenProjectedDocument_whenDownloaded_thenStreamsItsContentFromSds() {
    EvidenceDocument document =
        new EvidenceDocument(
            DOCUMENT_ID,
            "GATEWAY_EVIDENCE",
            "original evidence.pdf",
            null,
            "application/pdf",
            12L,
            Instant.parse("2026-09-28T15:10:27.430Z"),
            "CIVIL_APPLY",
            "checksum");
    givenQueryReturns(document);
    Resource resource = mock(Resource.class);
    when(sdsService.getEvidenceFile(APPLICATION_ID, DOCUMENT_ID, "original evidence.pdf"))
        .thenReturn(resource);

    EvidenceDocumentDownload download = useCase.downloadDocument(APPLICATION_ID, DOCUMENT_ID);

    assertThat(download.document()).isSameAs(document);
    assertThat(download.resource()).isSameAs(resource);
  }

  @Test
  void givenNoProjectedDocument_whenDownloaded_thenThrowsNotFoundWithoutCallingSds() {
    givenQueryReturns(null);

    assertThatExceptionOfType(ResourceNotFoundException.class)
        .isThrownBy(() -> useCase.downloadDocument(APPLICATION_ID, DOCUMENT_ID))
        .withMessageContaining(DOCUMENT_ID.toString());
    verifyNoInteractions(sdsService);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenIncompleteAuthorization_whenDownloadingSubmittedDocument_thenDeniesAccess(
      boolean hasRole) {
    when(queryGateway.query(
            new FindDraftDocumentQuery(APPLICATION_ID, DOCUMENT_ID), DraftDocumentResult.class))
        .thenReturn(CompletableFuture.completedFuture(new DraftDocumentResult(false, null)));
    when(authorization.hasAppRole("LAA_CASEWORKER")).thenReturn(hasRole);
    if (hasRole) {
      when(authorization.hasName()).thenReturn(false);
    }

    assertThatExceptionOfType(AccessDeniedException.class)
        .isThrownBy(() -> useCase.downloadDocument(APPLICATION_ID, DOCUMENT_ID));
    verifyNoInteractions(sdsService);
  }

  private void givenQueryReturns(EvidenceDocument document) {
    when(queryGateway.query(
            new FindDraftDocumentQuery(APPLICATION_ID, DOCUMENT_ID), DraftDocumentResult.class))
        .thenReturn(CompletableFuture.completedFuture(new DraftDocumentResult(false, null)));
    when(authorization.hasAppRole("LAA_CASEWORKER")).thenReturn(true);
    when(authorization.hasName()).thenReturn(true);
    when(queryGateway.query(
            new FindApplicationDocumentQuery(APPLICATION_ID, DOCUMENT_ID), EvidenceDocument.class))
        .thenReturn(CompletableFuture.completedFuture(document));
  }

  @ParameterizedTest
  @ValueSource(strings = {".pdf", ".PDF", ".png", ""})
  void givenSuffixWithoutFilename_whenDownloaded_thenUsesPersistedKey(String suffix) {
    EvidenceDocument document =
        new EvidenceDocument(
            DOCUMENT_ID,
            null,
            null,
            null,
            "application/pdf",
            12L,
            Instant.now(),
            "CIVIL_APPLY",
            null,
            suffix);
    givenQueryReturns(document);
    Resource resource = mock(Resource.class);
    when(sdsService.getEvidenceFile(APPLICATION_ID, DOCUMENT_ID, DOCUMENT_ID + suffix))
        .thenReturn(resource);

    assertThat(useCase.downloadDocument(APPLICATION_ID, DOCUMENT_ID).resource()).isSameAs(resource);
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {" "})
  void givenDocumentWithoutFilename_whenDownloaded_thenRetrievesFromSds(String filename) {
    EvidenceDocument document =
        new EvidenceDocument(
            DOCUMENT_ID,
            null,
            filename,
            null,
            "application/pdf",
            12L,
            Instant.now(),
            "CIVIL_APPLY",
            null);
    givenQueryReturns(document);
    Resource resource = mock(Resource.class);
    when(sdsService.getEvidenceFile(APPLICATION_ID, DOCUMENT_ID, filename)).thenReturn(resource);

    EvidenceDocumentDownload download = useCase.downloadDocument(APPLICATION_ID, DOCUMENT_ID);

    assertThat(download.document()).isSameAs(document);
    assertThat(download.resource()).isSameAs(resource);
  }
}
