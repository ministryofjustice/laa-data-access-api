package uk.gov.justice.laa.dstew.access.command.application.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.multipart.MultipartFile;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftOffice;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftOfficeQuery;
import uk.gov.justice.laa.dstew.access.document.DocumentUploadResult;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.service.sds.SdsUploadResult;
import uk.gov.justice.laa.dstew.access.testutils.AuthenticatedCallerFixture;

@ExtendWith(MockitoExtension.class)
class UploadDocumentUseCaseTest {

  private static final AuthenticatedCaller CALLER =
      AuthenticatedCallerFixture.providerForOffice("1A001B");

  @Mock private SdsService sdsService;
  @Mock private RetryingCommandDispatcher dispatcher;
  @Mock private QueryGateway queryGateway;
  @Mock private OfficeCodeWriteAccessPolicy officePolicy;
  @Mock private AuthenticatedCallerFactory callerFactory;

  @InjectMocks private UploadDocumentUseCase uploadDocumentUseCase;

  @BeforeEach
  void authenticateProviderCaller() {
    when(callerFactory.currentCaller()).thenReturn(CALLER);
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
    var order = inOrder(queryGateway, officePolicy, sdsService);
    order
        .verify(queryGateway)
        .query(new ApplicationDraftOfficeQuery(applicationId), ApplicationDraftOffice.class);
    order.verify(officePolicy).requireOfficeCodeWriteAccess("1A001B", CALLER);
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
    var order = inOrder(queryGateway, officePolicy, sdsService, dispatcher);
    order
        .verify(queryGateway)
        .query(new ApplicationDraftOfficeQuery(applicationId), ApplicationDraftOffice.class);
    order.verify(officePolicy).requireOfficeCodeWriteAccess("1A001B", CALLER);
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

  @Test
  void givenCallerCannotWriteDraft_whenUploading_thenRejectsBeforeSideEffects() {
    UUID applicationId = UUID.randomUUID();
    MockMultipartFile file =
        new MockMultipartFile("file", "report.pdf", "application/pdf", new byte[12]);
    givenDraftExists(applicationId, true);
    doThrow(new AccessDeniedException("Caller is not authorised to write this resource"))
        .when(officePolicy)
        .requireOfficeCodeWriteAccess("1A001B", CALLER);

    assertThatThrownBy(() -> uploadDocumentUseCase.execute(applicationId, file))
        .isInstanceOf(AccessDeniedException.class);

    verifyNoInteractions(sdsService, dispatcher);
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
    ApplicationDraftOffice draft = exists ? new ApplicationDraftOffice("1A001B") : null;
    when(queryGateway.query(
            new ApplicationDraftOfficeQuery(applicationId), ApplicationDraftOffice.class))
        .thenReturn(CompletableFuture.completedFuture(draft));
  }
}
