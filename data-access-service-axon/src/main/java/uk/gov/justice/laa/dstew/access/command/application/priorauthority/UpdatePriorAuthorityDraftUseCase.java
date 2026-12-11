package uk.gov.justice.laa.dstew.access.command.application.priorauthority;

import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_PROVIDER;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;

/**
 * Dispatches an update-prior-authority-draft command. Draft content is written synchronously to the
 * draft store within the command handler, so no projection wait is required before it is readable.
 */
@Component
public class UpdatePriorAuthorityDraftUseCase {

  private final RetryingCommandDispatcher dispatcher;

  public UpdatePriorAuthorityDraftUseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Dispatches the update-draft command to update an existing draft submission. */
  @AllowApiCaseworker
  public void execute(UpdatePriorAuthorityDraftCommand command) {
    if (!command.caller().delegatedScopes().contains(ACCESS_AS_PROVIDER)) {
      throw new AccessDeniedException("Provider scope is required for draft writes");
    }
    dispatcher.dispatch(command);
  }
}
