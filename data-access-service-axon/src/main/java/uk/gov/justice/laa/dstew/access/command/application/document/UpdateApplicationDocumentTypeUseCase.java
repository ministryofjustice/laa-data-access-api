package uk.gov.justice.laa.dstew.access.command.application.document;

import java.time.Instant;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentTypeUpdateCommand;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Sets the classification of an Application draft document. */
@Component
@RequiredArgsConstructor
public class UpdateApplicationDocumentTypeUseCase {
  private final RetryingCommandDispatcher dispatcher;

  /**
   * Updates the classification of an application draft document.
   *
   * @param applicationId the application ID
   * @param documentId the document ID
   * @param type the new document type
   * @param caller the authenticated caller
   * @return the time of the update
   */
  @AllowApiCaseworker
  public Instant execute(
      UUID applicationId, UUID documentId, String type, AuthenticatedCaller caller) {
    Instant now = Instant.now();
    dispatcher.dispatch(
        new ApplicationDocumentTypeUpdateCommand(applicationId, documentId, type, now, caller));
    return now;
  }
}
