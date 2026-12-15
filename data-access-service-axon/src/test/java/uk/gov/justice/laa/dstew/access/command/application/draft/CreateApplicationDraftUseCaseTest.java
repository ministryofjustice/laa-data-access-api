package uk.gov.justice.laa.dstew.access.command.application.draft;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.testutils.AuthenticatedCallerFixture;

class CreateApplicationDraftUseCaseTest {

  private final RetryingCommandDispatcher dispatcher = mock(RetryingCommandDispatcher.class);
  private final CreateApplicationDraftUseCase useCase =
      new CreateApplicationDraftUseCase(dispatcher);

  @Test
  void givenCommand_whenExecute_thenDispatchesViaRetryingDispatcher() {
    CreateApplicationDraftCommand command = stubCommand();

    useCase.execute(command);

    verify(dispatcher).dispatch(command);
  }

  private CreateApplicationDraftCommand stubCommand() {
    UUID id = UUID.randomUUID();
    return new CreateApplicationDraftCommand(
        id,
        "APPLICATION_IN_PROGRESS",
        "LAA-123",
        Map.of("id", id.toString()),
        "{}",
        1,
        "BaseCivilApplication.json",
        Instant.now(),
        List.of(),
        AuthenticatedCallerFixture.providerForOffice("1A001B"));
  }
}
