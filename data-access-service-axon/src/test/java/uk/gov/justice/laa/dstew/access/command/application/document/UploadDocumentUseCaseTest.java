package uk.gov.justice.laa.dstew.access.command.application.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.time.Instant;
import java.util.List;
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
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.Spy;
import org.mockito.junit.jupiter.MockitoExtension;
import org.slf4j.LoggerFactory;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.multipart.MultipartFile;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentDeleteCommand;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessResult;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.document.DocumentUploadResult;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.model.DocumentType;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.service.sds.SdsDeleteResult;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.service.sds.SdsUploadResult;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

@ExtendWith(MockitoExtension.class)
class UploadDocumentUseCaseTest {

  @Mock private SdsService sdsService;
  @Mock private RetryingCommandDispatcher dispatcher;
  @Mock private QueryGateway queryGateway;
  @Spy private ErrorReporter errorReporter = new ErrorReporter();
  @Spy private AuthenticatedCallerFactory callerFactory = new AuthenticatedCallerFactory();
  @Spy private OfficeCodeWriteAccessPolicy accessPolicy = new OfficeCodeWriteAccessPolicy();

  @InjectMocks private UploadDocumentUseCase uploadDocumentUseCase;

  @BeforeEach
  void authenticateProvider() {
    authenticate("access_as_provider");
  }

  private void authenticate(String scope) {
    var jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("scp", scope)
            .claim("LAA_ACCOUNTS", List.of("OFFICE-A"))
            .claim("sub", "user")
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  }

  @AfterEach
  void clearAuthentication() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void givenRoleWithoutDelegatedScope_whenUploading_thenRejectsBeforeSds() {
    var jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .claim("roles", List.of("LAA_CASEWORKER"))
            .claim("sub", "user")
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, true);

    assertThatThrownBy(
            () ->
                uploadDocumentUseCase.execute(
                    applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY"))
        .isInstanceOf(AccessDeniedException.class);
    verifyNoInteractions(sdsService, dispatcher);
  }

  @ParameterizedTest
  @ValueSource(strings = {"access_as_provider", "access_as_user"})
  void givenDelegatedScope_whenUploadingOpenDraft_thenSucceeds(String scope) {
    authenticate(scope);
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            ArgumentMatchers.eq(applicationId),
            ArgumentMatchers.any(UUID.class),
            ArgumentMatchers.eq(file)))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));

    assertThat(
            uploadDocumentUseCase
                .execute(applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY")
                .documentId())
        .isNotNull();
  }

  @Test
  void givenProviderWithoutOwningOffice_whenUploading_thenRejectsBeforeSds() {
    authenticate("access_as_provider");
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, true, "OTHER-OFFICE");

    assertThatThrownBy(
            () ->
                uploadDocumentUseCase.execute(
                    applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY"))
        .isInstanceOf(AccessDeniedException.class);
    verifyNoInteractions(sdsService, dispatcher);
  }

  @Test
  void givenEmptyType_whenUploading_thenRecordsUnassignedType() {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            ArgumentMatchers.eq(applicationId), ArgumentMatchers.any(), ArgumentMatchers.eq(file)))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));

    uploadDocumentUseCase.execute(applicationId, file, "", "CIVIL_APPLY");

    ArgumentCaptor<ApplicationDocumentUploadCommand> command =
        ArgumentCaptor.forClass(ApplicationDocumentUploadCommand.class);
    verify(dispatcher).dispatch(command.capture());
    assertThat(command.getValue().documentType()).isNull();
  }

  @Test
  void givenInvalidType_whenUploading_thenRejectsBeforeSds() {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, true);

    assertThatThrownBy(
            () -> uploadDocumentUseCase.execute(applicationId, file, "INVALID", "CIVIL_APPLY"))
        .isInstanceOf(ValidationException.class);
    verifyNoInteractions(sdsService, dispatcher);
  }

  @ParameterizedTest
  @EnumSource(DocumentType.class)
  void givenAllowedType_whenUploading_thenRecordsIt(DocumentType type) {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            ArgumentMatchers.eq(applicationId), ArgumentMatchers.any(), ArgumentMatchers.eq(file)))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    uploadDocumentUseCase.execute(applicationId, file, type.getValue(), "CIVIL_APPLY");
    ArgumentCaptor<ApplicationDocumentUploadCommand> command =
        ArgumentCaptor.forClass(ApplicationDocumentUploadCommand.class);
    verify(dispatcher).dispatch(command.capture());
    assertThat(command.getValue().documentType()).isEqualTo(type.getValue());
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenNonDraft_whenUploading_thenRejectsBeforeSds(boolean metadataUpload) {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "report.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, false);

    assertThatThrownBy(
            () -> {
              if (metadataUpload) {
                uploadDocumentUseCase.execute(
                    applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY");
              } else {
                uploadDocumentUseCase.execute(applicationId, file);
              }
            })
        .isInstanceOf(ResourceNotFoundException.class)
        .hasMessageContaining(applicationId.toString());
    verifyNoInteractions(sdsService, dispatcher);
  }

  @Test
  void givenValidFileAndApplicationId_whenExecute_thenDelegatesToSdsServiceAndReturnsResponse() {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "test-file.pdf", "application/pdf", "test content".getBytes());
    SdsUploadResult expectedResponse = mock(SdsUploadResult.class);
    givenDraftExists(applicationId, true);
    when(sdsService.saveFile(applicationId, file)).thenReturn(expectedResponse);

    SdsUploadResult actualResponse = uploadDocumentUseCase.execute(applicationId, file);

    assertThat(actualResponse).isEqualTo(expectedResponse);
    verify(sdsService).saveFile(applicationId, file);
    var order = inOrder(queryGateway, sdsService);
    order
        .verify(queryGateway)
        .query(
            new ApplicationDraftUploadAccessQuery(applicationId),
            ApplicationDraftUploadAccessResult.class);
    order.verify(sdsService).saveFile(applicationId, file);
    verifyNoInteractions(dispatcher);
  }

  @Test
  void givenDocumentMetadata_whenExecute_thenDispatchesUploadCommandAfterSavingToSds() {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile(
            "file", "test-file.pdf", "application/pdf", "test content".getBytes());
    SdsUploadResult response = new SdsUploadResult(null, null, "checksum");
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            ArgumentMatchers.eq(applicationId),
            ArgumentMatchers.any(UUID.class),
            ArgumentMatchers.eq(file)))
        .thenReturn(response);

    DocumentUploadResult result =
        uploadDocumentUseCase.execute(applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY");

    ArgumentCaptor<ApplicationDocumentUploadCommand> commandCaptor =
        ArgumentCaptor.forClass(ApplicationDocumentUploadCommand.class);
    verify(dispatcher).dispatch(commandCaptor.capture());
    var order = inOrder(queryGateway, dispatcher, sdsService);
    order
        .verify(queryGateway)
        .query(
            new ApplicationDraftUploadAccessQuery(applicationId),
            ApplicationDraftUploadAccessResult.class);
    order.verify(sdsService).saveEvidenceFile(applicationId, result.documentId(), file);
    order.verify(dispatcher).dispatch(commandCaptor.getValue());
    assertThat(commandCaptor.getValue())
        .extracting(
            ApplicationDocumentUploadCommand::applicationId,
            ApplicationDocumentUploadCommand::documentType,
            ApplicationDocumentUploadCommand::size,
            ApplicationDocumentUploadCommand::contentType,
            ApplicationDocumentUploadCommand::checksum,
            ApplicationDocumentUploadCommand::sourceService,
            ApplicationDocumentUploadCommand::originalFilename)
        .containsExactly(
            applicationId,
            "GATEWAY_EVIDENCE",
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            "test-file.pdf");
    assertThat(commandCaptor.getValue().documentId()).isNotNull();
    verify(sdsService).saveEvidenceFile(applicationId, commandCaptor.getValue().documentId(), file);
    assertThat(result)
        .extracting(
            DocumentUploadResult::documentId,
            DocumentUploadResult::fileName,
            DocumentUploadResult::fileType,
            DocumentUploadResult::contentType,
            DocumentUploadResult::size,
            DocumentUploadResult::sourceService,
            DocumentUploadResult::checksum)
        .containsExactly(
            commandCaptor.getValue().documentId(),
            "test-file.pdf",
            "PDF",
            "application/pdf",
            12L,
            "CIVIL_APPLY",
            "checksum");
  }

  @ParameterizedTest
  @ValueSource(strings = {"evidence.PDF", "evidence"})
  void givenPersistenceFailure_whenUploaded_thenDeletesOnlyUploadedObject(String filename) {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", filename, "application/pdf", new byte[12]);
    var failure = new IllegalStateException("event append failed");
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            ArgumentMatchers.eq(applicationId),
            ArgumentMatchers.any(UUID.class),
            ArgumentMatchers.eq(file)))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    doThrow(failure)
        .when(dispatcher)
        .dispatch(ArgumentMatchers.any(ApplicationDocumentUploadCommand.class));

    assertThatThrownBy(
            () ->
                uploadDocumentUseCase.execute(
                    applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY"))
        .isSameAs(failure);

    ArgumentCaptor<ApplicationDocumentUploadCommand> command =
        ArgumentCaptor.forClass(ApplicationDocumentUploadCommand.class);
    verify(dispatcher).dispatch(command.capture());
    verify(sdsService).saveEvidenceFile(applicationId, command.getValue().documentId(), file);
    verify(sdsService).deleteEvidenceFile(applicationId, command.getValue().documentId(), filename);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenSdsDeletionFailure_whenPersistenceFails_thenLogsAndPreservesFailure(
      boolean throwsException) {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    var failure = new IllegalStateException("event commit failed");
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            ArgumentMatchers.eq(applicationId),
            ArgumentMatchers.any(UUID.class),
            ArgumentMatchers.eq(file)))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    doThrow(failure)
        .when(dispatcher)
        .dispatch(ArgumentMatchers.any(ApplicationDocumentUploadCommand.class));
    var deletion =
        when(
            sdsService.deleteEvidenceFile(
                ArgumentMatchers.eq(applicationId),
                ArgumentMatchers.any(UUID.class),
                ArgumentMatchers.eq("evidence.pdf")));
    if (throwsException) {
      deletion.thenThrow(new IllegalStateException("SDS unavailable"));
    } else {
      deletion.thenReturn(
          new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion("key", 500))));
    }
    Logger logger = (Logger) LoggerFactory.getLogger(ErrorReporter.class);
    ListAppender<ILoggingEvent> appender = new ListAppender<>();
    appender.start();
    logger.addAppender(appender);
    try {
      assertThatThrownBy(
              () ->
                  uploadDocumentUseCase.execute(
                      applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY"))
          .isSameAs(failure);
      ArgumentCaptor<ApplicationDocumentUploadCommand> command =
          ArgumentCaptor.forClass(ApplicationDocumentUploadCommand.class);
      verify(dispatcher).dispatch(command.capture());
      assertThat(appender.list)
          .anySatisfy(
              event ->
                  assertThat(event.getFormattedMessage())
                      .contains(
                          applicationId.toString(), command.getValue().documentId().toString()));
    } finally {
      logger.detachAppender(appender);
      appender.stop();
    }
  }

  @ParameterizedTest
  @MethodSource("deletionResponses")
  void givenDeletionResponse_whenPersistenceFails_thenReportsUnconfirmedCleanup(
      SdsDeleteResult deletion, boolean reported) {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "evidence.pdf", "application/pdf", new byte[12]);
    var failure = new IllegalStateException("event commit failed");
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            ArgumentMatchers.eq(applicationId),
            ArgumentMatchers.any(UUID.class),
            ArgumentMatchers.eq(file)))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    doThrow(failure)
        .when(dispatcher)
        .dispatch(ArgumentMatchers.any(ApplicationDocumentUploadCommand.class));
    when(sdsService.deleteEvidenceFile(
            ArgumentMatchers.eq(applicationId),
            ArgumentMatchers.any(UUID.class),
            ArgumentMatchers.eq("evidence.pdf")))
        .thenReturn(deletion);

    assertThatThrownBy(
            () ->
                uploadDocumentUseCase.execute(
                    applicationId, file, "GATEWAY_EVIDENCE", "CIVIL_APPLY"))
        .isSameAs(failure);
    verify(errorReporter, reported ? org.mockito.Mockito.times(1) : never())
        .report(ArgumentMatchers.contains(applicationId.toString()), ArgumentMatchers.any());
  }

  private static Stream<Arguments> deletionResponses() {
    var deleted = new SdsDeleteResult.DocumentDeletion("key", 204);
    return Stream.of(
        Arguments.of(null, true),
        Arguments.of(new SdsDeleteResult(null), true),
        Arguments.of(new SdsDeleteResult(List.of()), true),
        Arguments.of(new SdsDeleteResult(List.of(deleted, deleted)), true),
        Arguments.of(
            new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion("key", null))), true),
        Arguments.of(
            new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion("key", 199))), true),
        Arguments.of(
            new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion("key", 300))), true),
        Arguments.of(new SdsDeleteResult(List.of(deleted)), false));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", ".PDF"})
  void givenRecordedSuffixOrHistoricalFilename_whenDeleted_thenUsesCorrectStorageKey(
      String suffix) {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    var metadata =
        new DocumentMetadata(documentId, null, Instant.EPOCH, 1L, null, null, null, false, suffix);
    when(dispatcher.dispatch(
            ArgumentMatchers.any(ApplicationDocumentDeleteCommand.class),
            ArgumentMatchers.eq(DeletedApplicationDocument.class)))
        .thenReturn(new DeletedApplicationDocument(metadata, "original.pdf"));
    String filename = suffix == null ? "original.pdf" : documentId + suffix;
    when(sdsService.deleteEvidenceFile(applicationId, documentId, filename))
        .thenReturn(new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion("key", 204))));

    new DeleteApplicationDocumentUseCase(dispatcher, sdsService, errorReporter)
        .execute(applicationId, documentId, null);

    var calls = inOrder(dispatcher, sdsService);
    calls
        .verify(dispatcher)
        .dispatch(
            ArgumentMatchers.any(ApplicationDocumentDeleteCommand.class),
            ArgumentMatchers.eq(DeletedApplicationDocument.class));
    calls.verify(sdsService).deleteEvidenceFile(applicationId, documentId, filename);
    verifyNoInteractions(errorReporter);
  }

  @Test
  void givenMissingOrSlashlessContentType_whenExecute_thenDerivesExpectedFileType() {
    UUID applicationId = UUID.randomUUID();
    MultipartFile noContentType = multipartFile(null);
    MultipartFile blankContentType = multipartFile(" ");
    MultipartFile slashlessContentType = multipartFile("pdf");
    SdsUploadResult response = new SdsUploadResult(null, null, "checksum");
    givenDraftExists(applicationId, true);
    when(sdsService.saveEvidenceFile(
            org.mockito.ArgumentMatchers.eq(applicationId),
            org.mockito.ArgumentMatchers.any(UUID.class),
            org.mockito.ArgumentMatchers.any(MultipartFile.class)))
        .thenReturn(response);

    DocumentUploadResult noContentTypeResult =
        uploadDocumentUseCase.execute(
            applicationId, noContentType, "GATEWAY_EVIDENCE", "CIVIL_APPLY");
    DocumentUploadResult blankContentTypeResult =
        uploadDocumentUseCase.execute(
            applicationId, blankContentType, "GATEWAY_EVIDENCE", "CIVIL_APPLY");
    DocumentUploadResult slashlessContentTypeResult =
        uploadDocumentUseCase.execute(
            applicationId, slashlessContentType, "GATEWAY_EVIDENCE", "CIVIL_APPLY");

    assertThat(noContentTypeResult.fileType()).isNull();
    assertThat(blankContentTypeResult.fileType()).isNull();
    assertThat(slashlessContentTypeResult.fileType()).isEqualTo("PDF");
  }

  private MultipartFile multipartFile(String contentType) {
    MultipartFile file = mock(MultipartFile.class);
    when(file.getOriginalFilename()).thenReturn("test-file");
    when(file.getContentType()).thenReturn(contentType);
    when(file.getSize()).thenReturn(12L);
    return file;
  }

  private void givenDraftExists(UUID applicationId, boolean exists) {
    givenDraftExists(applicationId, exists, "OFFICE-A");
  }

  private void givenDraftExists(UUID applicationId, boolean exists, String officeCode) {
    when(queryGateway.query(
            new ApplicationDraftUploadAccessQuery(applicationId),
            ApplicationDraftUploadAccessResult.class))
        .thenReturn(
            CompletableFuture.completedFuture(
                new ApplicationDraftUploadAccessResult(exists, officeCode)));
  }
}
