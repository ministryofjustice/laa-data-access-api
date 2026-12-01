package uk.gov.justice.laa.dstew.access.command.application.handler;

import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftV2Command;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;

/** Rejects submissions that cannot yet provide an expected draft version. */
@Component
public class SubmitApplicationDraftV2CommandHandler {
  @CommandHandler
  public UUID handle(SubmitApplicationDraftV2Command command) {
    throw new ApplicationVersionConflictException(command.applicationId(), -1);
  }
}
