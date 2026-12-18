package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Dispatches the document type change and waits for it to commit. */
@Component
public class UpdateApplicationDraftDocumentTypeV1UseCase {
  private final RetryingCommandDispatcher dispatcher;
  private final Clock clock;

  public UpdateApplicationDraftDocumentTypeV1UseCase(
      RetryingCommandDispatcher dispatcher, Clock clock) {
    this.dispatcher = dispatcher;
    this.clock = clock;
  }

  /** Applies the requested classification, or succeeds without a write if it is already set. */
  @AllowApiCaseworker
  public UpdateApplicationDraftDocumentTypeV1Result execute(
      UUID applicationId, UUID documentId, String documentType, AuthenticatedCaller caller) {
    String currentType =
        dispatcher.dispatch(
            new UpdateApplicationDraftDocumentTypeV1Command(
                applicationId, documentId, documentType, Instant.now(clock), caller),
            String.class);
    return new UpdateApplicationDraftDocumentTypeV1Result(documentId, currentType);
  }
}
