package uk.gov.justice.laa.dstew.access.command.application.priorauthority.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.Mockito.doNothing;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import java.io.IOException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.multipart.MultipartFile;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.FindPriorAuthorityDraftQuery;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentUploadCommand;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftSummary;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.ValidateApplicationGrantedCommand;
import uk.gov.justice.laa.dstew.access.exception.InvalidApplicationStateException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.service.sds.SdsUploadResult;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

@ExtendWith(MockitoExtension.class)
class UploadEvidenceDocumentUseCaseTest {

  private static final AuthenticatedCaller CALLER =
      new AuthenticatedCaller(
          Optional.empty(), Set.of("access_as_provider"), Set.of("1A001B"), Set.of());

  @Mock private QueryGateway queryGateway;
  @Mock private RetryingCommandDispatcher dispatcher;
  @Mock private SdsService sdsService;

  private static Stream<Arguments> missingDrafts() {
    return Stream.of(Arguments.of(PriorAuthorityDraftSummary.NONE), Arguments.of((Object) null));
  }

  @BeforeEach
  void authenticateProviderScope() {
    Jwt jwt =
        Jwt.withTokenValue("provider")
            .header("alg", "none")
            .subject("provider")
            .claim("scp", "access_as_provider")
            .issuedAt(java.time.Instant.now())
            .expiresAt(java.time.Instant.now().plusSeconds(60))
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void givenDraftExists_whenExecute_thenValidatesApplicationAndDispatchesUploadCommand() {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    UUID priorAuthorityId = UUID.randomUUID();
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", "%PDF-content".getBytes());

    stubDraft(priorAuthorityId, new PriorAuthorityDraftSummary(applicationId, "1A001B", null));
    doNothing().when(dispatcher).dispatch(new ValidateApplicationGrantedCommand(applicationId));
    when(sdsService.saveEvidenceFile(
            org.mockito.ArgumentMatchers.eq(priorAuthorityId),
            org.mockito.ArgumentMatchers.any(UUID.class),
            org.mockito.ArgumentMatchers.eq(file)))
        .thenReturn(new SdsUploadResult(null, null, "abc123"));
    doNothing()
        .when(dispatcher)
        .dispatch(org.mockito.ArgumentMatchers.any(PriorAuthorityDocumentUploadCommand.class));

    var response = useCase.execute(priorAuthorityId, file, "CIVIL_APPLY", CALLER);

    assertThat(response.documentId()).isNotNull();
    assertThat(response.fileType()).isEqualTo("PDF");
    assertThat(response.contentType()).isEqualTo("application/pdf");
    assertThat(response.sourceService()).isEqualTo("CIVIL_APPLY");
    assertThat(response.checksum()).isEqualTo("abc123");
    verify(dispatcher).dispatch(new ValidateApplicationGrantedCommand(applicationId));
    verify(sdsService)
        .saveEvidenceFile(
            org.mockito.ArgumentMatchers.eq(priorAuthorityId),
            org.mockito.ArgumentMatchers.eq(response.documentId()),
            org.mockito.ArgumentMatchers.eq(file));
    ArgumentCaptor<PriorAuthorityDocumentUploadCommand> commandCaptor =
        ArgumentCaptor.forClass(PriorAuthorityDocumentUploadCommand.class);
    verify(dispatcher).dispatch(commandCaptor.capture());
    assertThat(commandCaptor.getValue())
        .isEqualTo(
            new PriorAuthorityDocumentUploadCommand(
                priorAuthorityId,
                response.documentId(),
                "CIVIL_APPLY",
                "abc123",
                response.uploadedAt(),
                "evidence.pdf",
                12L,
                "application/pdf",
                CALLER));
  }

  @ParameterizedTest
  @MethodSource("missingDrafts")
  void givenDraftMissing_whenExecute_thenThrowsNotFound(PriorAuthorityDraftSummary missingDraft) {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    UUID priorAuthorityId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", "%PDF-content".getBytes());

    stubDraft(priorAuthorityId, missingDraft);

    assertThatExceptionOfType(ResourceNotFoundException.class)
        .isThrownBy(() -> useCase.execute(priorAuthorityId, file, "CIVIL_APPLY", CALLER));
  }

  @Test
  void givenSubmitted_whenExecute_thenRejectsAsNotDraftWithoutUploadingToSds() {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    UUID priorAuthorityId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", "%PDF-content".getBytes());
    stubDraft(priorAuthorityId, PriorAuthorityDraftSummary.SUBMITTED);

    assertThatExceptionOfType(ValidationException.class)
        .isThrownBy(() -> useCase.execute(priorAuthorityId, file, "CIVIL_APPLY", CALLER))
        .satisfies(
            e ->
                assertThat(e.errors())
                    .containsExactly("Documents can only be changed on a prior authority draft"));

    verifyNoInteractions(dispatcher, sdsService);
  }

  @Test
  void givenSdsReturnsNull_whenExecute_thenDispatchesCommandWithNullChecksum() {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    UUID priorAuthorityId = UUID.randomUUID();
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", "%PDF-content".getBytes());

    stubDraft(priorAuthorityId, new PriorAuthorityDraftSummary(applicationId, "1A001B", null));
    doNothing().when(dispatcher).dispatch(new ValidateApplicationGrantedCommand(applicationId));
    when(sdsService.saveEvidenceFile(
            org.mockito.ArgumentMatchers.eq(priorAuthorityId),
            org.mockito.ArgumentMatchers.any(UUID.class),
            org.mockito.ArgumentMatchers.eq(file)))
        .thenReturn(null);
    doNothing()
        .when(dispatcher)
        .dispatch(org.mockito.ArgumentMatchers.any(PriorAuthorityDocumentUploadCommand.class));

    useCase.execute(priorAuthorityId, file, "CIVIL_APPLY", CALLER);

    ArgumentCaptor<PriorAuthorityDocumentUploadCommand> commandCaptor =
        ArgumentCaptor.forClass(PriorAuthorityDocumentUploadCommand.class);
    verify(dispatcher).dispatch(commandCaptor.capture());
    assertThat(commandCaptor.getValue().checksum()).isNull();
  }

  @Test
  void givenApplicationNotGranted_whenExecute_thenThrowsAndDoesNotDispatchUploadCommand() {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    UUID priorAuthorityId = UUID.randomUUID();
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", "%PDF-content".getBytes());

    stubDraft(priorAuthorityId, new PriorAuthorityDraftSummary(applicationId, "1A001B", null));
    doThrow(new InvalidApplicationStateException(applicationId, "IN_PROGRESS"))
        .when(dispatcher)
        .dispatch(new ValidateApplicationGrantedCommand(applicationId));

    assertThatExceptionOfType(InvalidApplicationStateException.class)
        .isThrownBy(() -> useCase.execute(priorAuthorityId, file, "CIVIL_APPLY", CALLER));

    verify(dispatcher).dispatch(new ValidateApplicationGrantedCommand(applicationId));
    verifyNoMoreInteractions(dispatcher);
  }

  @Test
  void givenNonPdfContent_whenExecute_thenRejectsBeforeUploadingToSds() {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.txt", "text/plain", "not a PDF".getBytes());

    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> useCase.execute(UUID.randomUUID(), file, "CIVIL_APPLY", CALLER))
        .withMessage("Unsupported document content type");

    verifyNoInteractions(sdsService);
  }

  @Test
  void givenPdfMimeWithInvalidSignature_whenExecute_thenRejectsBeforeUploadingToSds() {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", "not a PDF".getBytes());

    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> useCase.execute(UUID.randomUUID(), file, "CIVIL_APPLY", CALLER))
        .withMessage("Uploaded file is not a valid PDF document");

    verifyNoInteractions(sdsService);
  }

  @Test
  void givenUnreadablePdf_whenExecute_thenRejectsBeforeUploadingToSds() throws IOException {
    UploadPriorAuthorityDocumentUseCase useCase =
        new UploadPriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, new OfficeCodeWriteAccessPolicy());
    MultipartFile file = mock(MultipartFile.class);
    when(file.getOriginalFilename()).thenReturn("evidence.pdf");
    when(file.getContentType()).thenReturn("application/pdf");
    when(file.getInputStream()).thenThrow(new IOException("Unable to read file"));

    assertThatExceptionOfType(IllegalArgumentException.class)
        .isThrownBy(() -> useCase.execute(UUID.randomUUID(), file, "CIVIL_APPLY", CALLER))
        .withMessage("Unable to validate uploaded document")
        .withCauseInstanceOf(IOException.class);

    verifyNoInteractions(sdsService);
  }

  private void stubDraft(UUID priorAuthorityId, PriorAuthorityDraftSummary draft) {
    when(queryGateway.query(
            new FindPriorAuthorityDraftQuery(priorAuthorityId), PriorAuthorityDraftSummary.class))
        .thenReturn(CompletableFuture.completedFuture(draft));
  }
}
