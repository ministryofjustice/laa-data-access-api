package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;

/** Dispatches a v1 submit-draft command. The Application is readable when the command commits. */
@Component
public class SubmitApplicationDraftV1UseCase {

  private final RetryingCommandDispatcher dispatcher;

  public SubmitApplicationDraftV1UseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Dispatches the submit command. */
  @AllowApiCaseworker
  public void submit(SubmitApplicationDraftV1Command command) {
    dispatcher.dispatch(command);
  }
}
