package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.DocumentFileSuffix;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.service.sds.SdsDeleteResult;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;

/** Commits deletion from the draft before attempting one best-effort cleanup. */
@Component
@RequiredArgsConstructor
public class DeleteApplicationDraftDocumentV1UseCase {
  private final RetryingCommandDispatcher dispatcher;
  private final SdsService sdsService;
  private final ErrorReporter errorReporter;
  private final Clock clock;

  /** Removes the evidence and attempts cleanup only when this request committed the deletion. */
  @AllowApiCaseworker
  public void execute(UUID applicationId, UUID documentId, AuthenticatedCaller caller) {
    EvidenceDocument evidence =
        dispatcher.dispatch(
            new DeleteApplicationDraftDocumentV1Command(
                applicationId, documentId, Instant.now(clock), caller),
            EvidenceDocument.class);
    if (evidence == null) {
      return;
    }

    String failure = "SDS did not confirm document cleanup";
    try {
      if (confirmed(
          sdsService.deleteEvidenceFile(applicationId, documentId, evidence.storageFilename()),
          documentId,
          evidence.storageFilename())) {
        return;
      }
    } catch (RuntimeException exception) {
      // Upstream exception messages can contain URLs, response bodies and storage keys.
      failure = "SDS document cleanup failed: " + exception.getClass().getSimpleName();
    }
    errorReporter.report(
        "Application draft document cleanup failed for applicationId=%s documentId=%s"
            .formatted(applicationId, documentId),
        new IllegalStateException(failure));
  }

  private static boolean confirmed(
      SdsDeleteResult result, UUID documentId, String originalFileName) {
    String fileId = documentId + DocumentFileSuffix.fromFilename(originalFileName);
    if (result == null || result.results() == null || result.results().size() != 1) {
      return false;
    }
    var deletion = result.results().getFirst();
    if (deletion == null || !fileId.equals(deletion.documentId()) || deletion.status() == null) {
      return false;
    }
    return switch (deletion.status()) {
      case 200, 204, 404 -> true;
      default -> false;
    };
  }
}
