package uk.gov.justice.laa.dstew.access.command.application.document;

import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentDeleteCommand;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.ApplicationDraftAccess;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;

/** Deletes the document logically before attempting best-effort SDS removal. */
@Component
@RequiredArgsConstructor
public class DeleteApplicationDocumentUseCase {
  private final RetryingCommandDispatcher dispatcher;
  private final SdsService sdsService;
  private final ErrorReporter errorReporter;

  @AllowApiCaseworker
  public void execute(UUID applicationId, UUID documentId, AuthenticatedCaller caller) {
    ApplicationDraftAccess.requireAccess();
    DeletedApplicationDocument deleted =
        dispatcher.dispatch(
            new ApplicationDocumentDeleteCommand(applicationId, documentId, Instant.now(), caller),
            DeletedApplicationDocument.class);
    String suffix = deleted.metadata().fileSuffix();
    String filename = suffix == null ? deleted.originalFilename() : documentId + suffix;
    try {
      var result = sdsService.deleteEvidenceFile(applicationId, documentId, filename);
      if (result == null
          || result.results() == null
          || result.results().size() != 1
          || result.results().getFirst().status() == null
          || result.results().getFirst().status() < 200
          || result.results().getFirst().status() >= 300) {
        throw new IllegalStateException("SDS did not confirm document deletion");
      }
    } catch (RuntimeException exception) {
      errorReporter.report(
          "Application document was deleted but SDS file deletion failed for applicationId=%s documentId=%s"
              .formatted(applicationId, documentId),
          exception);
    }
  }
}
