package uk.gov.justice.laa.dstew.access.command.application.update;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;

class UpdateApplicationUseCaseTest {

  @Test
  void givenUpdateCommand_whenExecuted_thenDispatchesViaRetryingDispatcher() {
    RetryingCommandDispatcher dispatcher = mock(RetryingCommandDispatcher.class);
    UpdateApplicationUseCase useCase = new UpdateApplicationUseCase(dispatcher);
    UpdateApplicationCommand command =
        new UpdateApplicationCommand(
            UUID.randomUUID(),
            "APPLICATION_SUBMITTED",
            Map.of(),
            Instant.parse("2026-01-01T00:00:00Z"));

    useCase.execute(command);

    verify(dispatcher).dispatch(command);
  }
}
