package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;

/**
 * Dispatches a submit-application-draft command. The Application is readable from its aggregate as
 * soon as the command commits.
 */
@Component
public class SubmitApplicationDraftUseCase {

  private final RetryingCommandDispatcher dispatcher;
  private final ApplicationDraftWriteAccess access;

  public SubmitApplicationDraftUseCase(
      RetryingCommandDispatcher dispatcher, ApplicationDraftWriteAccess access) {
    this.dispatcher = dispatcher;
    this.access = access;
  }

  /** Dispatches the command. */
  @AllowApiCaseworker
  public void submit(SubmitApplicationDraftCommand command) {
    access.requireDraft(command.applicationId());
    dispatcher.dispatch(command);
  }
}
