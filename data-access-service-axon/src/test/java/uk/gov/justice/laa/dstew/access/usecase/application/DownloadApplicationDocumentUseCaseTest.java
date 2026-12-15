package uk.gov.justice.laa.dstew.access.usecase.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.core.io.Resource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationDocumentQuery;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.EvidenceDocumentDownload;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;

@ExtendWith(MockitoExtension.class)
class DownloadApplicationDocumentUseCaseTest {

  private static final UUID APPLICATION_ID = UUID.randomUUID();
  private static final UUID DOCUMENT_ID = UUID.randomUUID();

  @Mock private QueryGateway queryGateway;
  @Mock private SdsService sdsService;

  @InjectMocks private DownloadApplicationDocumentUseCase useCase;

  @BeforeEach
  void authenticate() {
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject("test")
            .claim("scp", "access_as_user")
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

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

  @Test
  void givenProviderAccounts_whenDownloaded_thenQueryUsesTrimmedNonBlankAccounts() {
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject("test")
            .claim("scp", "access_as_provider")
            .claim("LAA_ACCOUNTS", List.of(" 0A123B ", " ", "0A123B"))
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    when(queryGateway.query(
            new FindApplicationDocumentQuery(APPLICATION_ID, DOCUMENT_ID, true, Set.of("0A123B")),
            EvidenceDocument.class))
        .thenReturn(CompletableFuture.completedFuture(null));

    assertThatExceptionOfType(ResourceNotFoundException.class)
        .isThrownBy(() -> useCase.downloadDocument(APPLICATION_ID, DOCUMENT_ID));
    verifyNoInteractions(sdsService);
  }

  private void givenQueryReturns(EvidenceDocument document) {
    when(queryGateway.query(
            new FindApplicationDocumentQuery(APPLICATION_ID, DOCUMENT_ID, false, Set.of()),
            EvidenceDocument.class))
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
