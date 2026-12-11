package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.DraftAccess;

/**
 * Dispatches a create-application-draft command. The Application is readable from its aggregate as
 * soon as the command commits.
 */
@Component
public class CreateApplicationDraftUseCase {

  private final RetryingCommandDispatcher dispatcher;
  private final ApplicationDraftWriteAccess access;

  public CreateApplicationDraftUseCase(
      RetryingCommandDispatcher dispatcher, ApplicationDraftWriteAccess access) {
    this.dispatcher = dispatcher;
    this.access = access;
  }

  /** Dispatches the command. */
  @AllowApiCaseworker
  public void execute(CreateApplicationDraftCommand command) {
    Object provider = command.applicationContent().get("provider");
    Object office = provider instanceof java.util.Map<?, ?> map ? map.get("officeCode") : null;
    DraftAccess.requireProvider();
    if (office instanceof String code) {
      access.requireOffice(code);
    }
    dispatcher.dispatch(command);
  }
}
