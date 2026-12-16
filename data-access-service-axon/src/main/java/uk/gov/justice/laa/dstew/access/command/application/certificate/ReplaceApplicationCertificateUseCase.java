package uk.gov.justice.laa.dstew.access.command.application.certificate;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;

/** Dispatches a certificate-replacement command. */
@Component
public class ReplaceApplicationCertificateUseCase {

  private final RetryingCommandDispatcher dispatcher;

  public ReplaceApplicationCertificateUseCase(RetryingCommandDispatcher dispatcher) {
    this.dispatcher = dispatcher;
  }

  /** Dispatches the replacement command to the Application aggregate. */
  @AllowApiCaseworker
  public void execute(ReplaceApplicationCertificateCommand command) {
    dispatcher.dispatch(command);
  }
}
