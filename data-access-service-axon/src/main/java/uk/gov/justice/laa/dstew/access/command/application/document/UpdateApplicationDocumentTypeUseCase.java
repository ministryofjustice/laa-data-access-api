package uk.gov.justice.laa.dstew.access.command.application.document;

import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentTypeUpdateCommand;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.ApplicationDraftAccess;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Sets the classification of an Application draft document. */
@Component
@RequiredArgsConstructor
public class UpdateApplicationDocumentTypeUseCase {
  private final RetryingCommandDispatcher dispatcher;

  @AllowApiCaseworker
  public Instant execute(
      UUID applicationId, UUID documentId, String type, AuthenticatedCaller caller) {
    ApplicationDraftAccess.requireAccess();
    Instant now = Instant.now();
    dispatcher.dispatch(
        new ApplicationDocumentTypeUpdateCommand(applicationId, documentId, type, now, caller));
    return now;
  }
}
