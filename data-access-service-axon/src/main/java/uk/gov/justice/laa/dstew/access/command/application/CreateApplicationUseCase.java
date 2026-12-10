package uk.gov.justice.laa.dstew.access.command.application;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;

/**
 * Dispatches a create-application command. The Application is readable from its aggregate as soon
 * as the command commits.
 */
@Component
public class CreateApplicationUseCase {

  private final RetryingCommandDispatcher dispatcher;

  public CreateApplicationUseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Dispatches the command. */
  @AllowApiCaseworker
  public void execute(CreateApplicationCommand command) {
    dispatcher.dispatch(command);
  }
}
