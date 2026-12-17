package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;

/**
 * Dispatches a submit-application-draft command. The Application is readable from its aggregate as
 * soon as the command commits.
 */
@Component
public class SubmitApplicationDraftUseCase {

  private final RetryingCommandDispatcher dispatcher;

  public SubmitApplicationDraftUseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Dispatches the command. */
  @AllowApiCaseworker
  public void submit(SubmitApplicationDraftCommand command) {
    SecurityHelper.requireProviderScope(command.caller().delegatedScopes());
    dispatcher.dispatch(command);
  }
}
