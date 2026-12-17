package uk.gov.justice.laa.dstew.access.command.application.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreatedEvent;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationEvolve;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;

class ApplicationDraftQueryHandlerTest {

  private final ApplicationDraftQueryHandler handler = new ApplicationDraftQueryHandler();
  private final UUID applicationId = UUID.randomUUID();
  private final ApplicationDraftExistsQuery query = new ApplicationDraftExistsQuery(applicationId);

  @Test
  void givenOpenDraft_whenQueried_thenExists() {
    assertThat(handler.handle(query, applicationWithDraft(Map.of("key", "value")))).isTrue();
  }

  @Test
  void givenErasedDraft_whenQueried_thenDoesNotExist() {
    assertThat(handler.handle(query, applicationWithDraft(null))).isFalse();
  }

  @Test
  void givenSubmittedApplication_whenQueried_thenDraftDoesNotExist() {
    ApplicationState state = new ApplicationState();
    ApplicationEvolve.apply(state, applicationCreatedEvent(applicationId));

    assertThat(handler.handle(query, application(state))).isFalse();
  }

  @Test
  void givenMissingApplication_whenQueried_thenDraftDoesNotExist() {
    assertThat(handler.handle(query, null)).isFalse();
  }

  private ApplicationAggregate applicationWithDraft(Map<String, Object> content) {
    ApplicationState state = new ApplicationState();
    ApplicationEvolve.apply(
        state,
        new ApplicationDraftStartedEvent(
            applicationId,
            1,
            "fingerprint",
            Instant.parse("2026-11-05T10:00:00Z"),
            null,
            "APPLICATION_SUBMITTED",
            "LAA-123",
            content,
            List.of()));
    return application(state);
  }

  private ApplicationAggregate application(ApplicationState state) {
    ApplicationAggregate application = mock(ApplicationAggregate.class);
    when(application.getApplicationId()).thenReturn(applicationId);
    when(application.getState()).thenReturn(state);
    return application;
  }
}
