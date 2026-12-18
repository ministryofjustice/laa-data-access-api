package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;

/** Dispatches the document type change and waits for it to commit. */
@Component
public class UpdateApplicationDraftDocumentTypeV1UseCase {
  private final RetryingCommandDispatcher dispatcher;

  public UpdateApplicationDraftDocumentTypeV1UseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Applies the requested classification, or succeeds without a write if it is already set. */
  @AllowApiCaseworker
  public void execute(UpdateApplicationDraftDocumentTypeV1Command command) {
    dispatcher.dispatch(command);
  }
}
