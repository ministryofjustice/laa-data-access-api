package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;

/** Dispatches a v1 create-draft command. The draft is readable when the command commits. */
@Component
public class CreateApplicationDraftV1UseCase {

  private final RetryingCommandDispatcher dispatcher;

  public CreateApplicationDraftV1UseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Dispatches the create command and returns the application version. */
  @AllowApiCaseworker
  public long execute(CreateApplicationDraftV1Command command) {
    return dispatcher.dispatch(command, Long.class);
  }
}
