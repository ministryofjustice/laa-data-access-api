package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;

/**
 * Dispatches a create-application-draft command. The Application is readable from its aggregate as
 * soon as the command commits.
 */
@Component
public class CreateApplicationDraftUseCase {

  private final RetryingCommandDispatcher dispatcher;

  public CreateApplicationDraftUseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Dispatches the command. */
  @AllowApiCaseworker
  public void execute(CreateApplicationDraftCommand command) {
    SecurityHelper.requireProviderScope(command.caller().delegatedScopes());
    dispatcher.dispatch(command);
  }
}
