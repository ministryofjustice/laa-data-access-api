package uk.gov.justice.laa.dstew.access.command.application.handler;

import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;

/** Rejects updates that cannot yet provide an expected draft version. */
@Component
public class UpdateApplicationDraftCommandHandler {
  @CommandHandler
  public long handle(UpdateApplicationDraftCommand command) {
    throw new ApplicationVersionConflictException(command.applicationId(), -1);
  }
}
