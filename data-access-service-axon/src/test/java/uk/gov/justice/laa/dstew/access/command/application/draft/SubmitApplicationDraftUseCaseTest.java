package uk.gov.justice.laa.dstew.access.command.application.draft;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.testutils.AuthenticatedCallerFixture;

class SubmitApplicationDraftUseCaseTest {

  private RetryingCommandDispatcher dispatcher;
  private SubmitApplicationDraftUseCase useCase;

  @BeforeEach
  void setUp() {
    dispatcher = mock(RetryingCommandDispatcher.class);
    useCase = new SubmitApplicationDraftUseCase(dispatcher);
  }

  @Test
  void givenCommand_whenSubmit_thenDispatchesViaRetryingDispatcher() {
    SubmitApplicationDraftCommand command = stubCommand();

    useCase.submit(command);

    verify(dispatcher).dispatch(command);
  }

  private SubmitApplicationDraftCommand stubCommand() {
    return new SubmitApplicationDraftCommand(
        UUID.randomUUID(), Instant.now(), AuthenticatedCallerFixture.providerForOffice("1A001B"));
  }
}
