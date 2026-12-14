package uk.gov.justice.laa.dstew.access.command.application.handler;

import java.time.Clock;
import java.time.Instant;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ApplicationCertificateUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ReplaceApplicationCertificateCommand;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;

/** Handles direct replacement of an Application certificate. */
@Component
public class ReplaceApplicationCertificateCommandHandler {

  private final Clock clock;

  public ReplaceApplicationCertificateCommandHandler(Clock clock) {
    this.clock = clock;
  }

  /** Appends the certificate as event content and publishes a new immutable data version. */
  @CommandHandler
  public void handle(
      ReplaceApplicationCertificateCommand command,
      @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
      ApplicationDataStore applicationDataStore,
      EventAppender eventAppender) {
    ApplicationCommandHandlerSupport.requireApplicationExists(application, command.applicationId());
    var state = application.getState();
    long nextDataVersion = state.getApplicationDataVersion() + 1;
    Instant occurredAt = Instant.now(clock);
    var updated =
        applicationDataStore
            .get(command.applicationId(), state.getApplicationDataVersion())
            .withCertificate(command.certificate());
    applicationDataStore.append(command.applicationId(), nextDataVersion, updated, occurredAt);
    eventAppender.append(
        new ApplicationCertificateUpdatedEvent(
            command.applicationId(), nextDataVersion, occurredAt, command.certificate()));
  }
}
