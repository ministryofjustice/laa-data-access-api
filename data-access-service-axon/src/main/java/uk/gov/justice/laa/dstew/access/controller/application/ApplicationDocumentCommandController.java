package uk.gov.justice.laa.dstew.access.controller.application;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import uk.gov.justice.laa.dstew.access.api.ApplicationDocumentCommandApi;
import uk.gov.justice.laa.dstew.access.command.application.document.DeleteApplicationDocumentUseCase;
import uk.gov.justice.laa.dstew.access.command.application.document.UpdateApplicationDocumentTypeUseCase;
import uk.gov.justice.laa.dstew.access.command.application.document.UploadDocumentUseCase;
import uk.gov.justice.laa.dstew.access.document.DocumentUploadResult;
import uk.gov.justice.laa.dstew.access.model.ApplicationDocumentTypeUpdateResponse;
import uk.gov.justice.laa.dstew.access.model.DocumentType;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.model.UpdateApplicationDocumentTypeRequest;
import uk.gov.justice.laa.dstew.access.model.UploadApplicationDocumentResponse;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodArguments;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodResponse;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;

/** HTTP command adapter for Application document command writes. */
@RestController
public class ApplicationDocumentCommandController implements ApplicationDocumentCommandApi {
  private final UploadDocumentUseCase uploadDocumentUseCase;
  private final UpdateApplicationDocumentTypeUseCase updateTypeUseCase;
  private final AuthenticatedCallerFactory callerFactory;
  private final DeleteApplicationDocumentUseCase deleteUseCase;

  /** Creates the command adapter. */
  public ApplicationDocumentCommandController(
      UploadDocumentUseCase uploadDocumentUseCase,
      UpdateApplicationDocumentTypeUseCase updateTypeUseCase,
      AuthenticatedCallerFactory callerFactory,
      DeleteApplicationDocumentUseCase deleteUseCase) {
    this.uploadDocumentUseCase = uploadDocumentUseCase;
    this.updateTypeUseCase = updateTypeUseCase;
    this.callerFactory = callerFactory;
    this.deleteUseCase = deleteUseCase;
  }

  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<ApplicationDocumentTypeUpdateResponse> updateApplicationDocumentType(
      ServiceName serviceName,
      UUID applicationId,
      UUID documentId,
      UpdateApplicationDocumentTypeRequest request) {
    Instant now =
        updateTypeUseCase.execute(
            applicationId,
            documentId,
            request.getDocumentType().getValue(),
            callerFactory.currentCaller());
    return ResponseEntity.ok(
        new ApplicationDocumentTypeUpdateResponse(documentId, now.atOffset(ZoneOffset.UTC)));
  }

  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<Void> deleteApplicationDocument(
      ServiceName serviceName, UUID applicationId, UUID documentId) {
    deleteUseCase.execute(applicationId, documentId, callerFactory.currentCaller());
    return ResponseEntity.noContent().build();
  }

  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<UploadApplicationDocumentResponse> uploadApplicationDocument(
      ServiceName serviceName, UUID id, MultipartFile file, DocumentType documentType) {
    DocumentUploadResult result =
        uploadDocumentUseCase.execute(id, file, documentType.getValue(), serviceName.getValue());
    UploadApplicationDocumentResponse response =
        new UploadApplicationDocumentResponse()
            .documentId(result.documentId())
            .fileName(result.fileName())
            .fileType(result.fileType())
            .contentType(result.contentType())
            .size(result.size())
            .uploadedAt(result.uploadedAt().atOffset(java.time.ZoneOffset.UTC))
            .sourceService(result.sourceService())
            .checksum(result.checksum());
    return ResponseEntity.status(HttpStatus.CREATED).body(response);
  }
}
