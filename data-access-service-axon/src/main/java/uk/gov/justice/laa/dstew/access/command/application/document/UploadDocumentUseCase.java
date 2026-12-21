package uk.gov.justice.laa.dstew.access.command.application.document;

import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccess;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUploadAccessQuery;
import uk.gov.justice.laa.dstew.access.document.DocumentUploadResult;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.service.sds.SdsUploadResult;

/** Uploads a document to SDS on behalf of an Application. */
@Component
public class UploadDocumentUseCase {

  private final SdsService sdsService;
  private final RetryingCommandDispatcher dispatcher;
  private final QueryGateway queryGateway;
  private final ErrorReporter errorReporter;
  private final OfficeCodeWriteAccessPolicy accessPolicy;

  /** Constructs the upload use case with an aggregate-backed draft check and command dispatch. */
  public UploadDocumentUseCase(
      SdsService sdsService,
      RetryingCommandDispatcher dispatcher,
      QueryGateway queryGateway,
      ErrorReporter errorReporter,
      OfficeCodeWriteAccessPolicy accessPolicy) {
    this.sdsService = sdsService;
    this.dispatcher = dispatcher;
    this.queryGateway = queryGateway;
    this.errorReporter = errorReporter;
    this.accessPolicy = accessPolicy;
  }

  /**
   * Uploads the given file to SDS under the application's folder.
   *
   * @param applicationId the application the document belongs to
   * @param file the file to upload
   * @return the upload response from SDS containing the file key and checksum
   */
  @AllowApiCaseworker
  public SdsUploadResult execute(UUID applicationId, MultipartFile file) {
    requireDraft(applicationId);
    return sdsService.saveFile(applicationId, file);
  }

  /** Uploads a file to SDS and records its non-filename metadata against the Application. */
  @AllowApiCaseworker
  public DocumentUploadResult execute(
      UUID applicationId,
      MultipartFile file,
      String documentType,
      String sourceService,
      AuthenticatedCaller caller) {
    requireDraftUploadAccess(applicationId, caller);
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.now();
    String filename = file.getOriginalFilename();
    SdsUploadResult response = sdsService.saveEvidenceFile(applicationId, documentId, file);
    try {
      dispatcher.dispatch(
          new ApplicationDocumentUploadCommand(
              applicationId,
              documentId,
              documentType,
              uploadedAt,
              file.getSize(),
              file.getContentType(),
              response.checksum(),
              sourceService,
              filename,
              caller));
    } catch (RuntimeException persistenceFailure) {
      try {
        var deletion = sdsService.deleteEvidenceFile(applicationId, documentId, filename);
        if (deletion == null
            || deletion.results() == null
            || deletion.results().size() != 1
            || deletion.results().getFirst().status() == null
            || deletion.results().getFirst().status() < 200
            || deletion.results().getFirst().status() >= 300) {
          throw new IllegalStateException("SDS did not confirm document deletion");
        }
      } catch (RuntimeException cleanupFailure) {
        errorReporter.report(
            "SDS upload compensation failed for applicationId=%s documentId=%s"
                .formatted(applicationId, documentId),
            cleanupFailure);
      }
      throw persistenceFailure;
    }
    return new DocumentUploadResult(
        documentId,
        filename,
        fileType(file.getContentType()),
        file.getContentType(),
        file.getSize(),
        uploadedAt,
        sourceService,
        response.checksum());
  }

  private void requireDraft(UUID applicationId) {
    if (!queryGateway.query(new ApplicationDraftExistsQuery(applicationId), Boolean.class).join()) {
      throw new ResourceNotFoundException(
          "No application draft found with Application ID: " + applicationId);
    }
  }

  private void requireDraftUploadAccess(UUID applicationId, AuthenticatedCaller caller) {
    accessPolicy.requireProviderScope(caller);
    ApplicationDraftUploadAccess access =
        queryGateway
            .query(
                new ApplicationDraftUploadAccessQuery(applicationId),
                ApplicationDraftUploadAccess.class)
            .join();
    if (!access.openDraft()) {
      throw new ResourceNotFoundException(
          "No application draft found with Application ID: " + applicationId);
    }
    accessPolicy.requireProviderOfficeCodeWriteAccess(access.officeCode(), caller);
  }

  private String fileType(String contentType) {
    if (contentType == null || contentType.isBlank()) {
      return null;
    }
    int separator = contentType.indexOf('/');
    return separator < 0
        ? contentType.toUpperCase()
        : contentType.substring(separator + 1).toUpperCase();
  }
}
