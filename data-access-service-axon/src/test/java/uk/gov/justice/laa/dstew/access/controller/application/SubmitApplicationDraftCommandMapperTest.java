package uk.gov.justice.laa.dstew.access.controller.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.testutils.AuthenticatedCallerFixture;

class SubmitApplicationDraftCommandMapperTest {

  private final SubmitApplicationDraftCommandMapper mapper =
      new SubmitApplicationDraftCommandMapper();
  private final AuthenticatedCaller caller = AuthenticatedCallerFixture.providerForOffice("1A001B");

  @Test
  void givenApplicationId_whenMapped_thenApplicationIdIsPreserved() {
    UUID applicationId = UUID.randomUUID();

    SubmitApplicationDraftCommand command = mapper.toSubmitCommand(applicationId, caller);

    assertThat(command.applicationId()).isEqualTo(applicationId);
    assertThat(command.caller()).isEqualTo(caller);
  }

  @Test
  void givenApplicationId_whenMapped_thenOccurredAtIsNotNull() {
    SubmitApplicationDraftCommand command = mapper.toSubmitCommand(UUID.randomUUID(), caller);

    assertThat(command.occurredAt()).isNotNull();
  }
}
