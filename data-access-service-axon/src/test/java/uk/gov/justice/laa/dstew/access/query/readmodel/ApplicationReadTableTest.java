package uk.gov.justice.laa.dstew.access.query.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.JdbcOperations;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemType;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemUnassigned;

class ApplicationReadTableTest {

  private static final Instant AT = Instant.parse("2026-12-18T10:00:00Z");

  private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
  private final StateManager states = mock(StateManager.class);
  private final ProcessingContext context = mock(ProcessingContext.class);
  private final ApplicationReadTable table = new ApplicationReadTable(jdbc);

  private final UUID applicationId = UUID.randomUUID();

  @Test
  void givenPriorAuthorityWorkItem_whenAssignedOrUnassigned_thenApplicationRowIsNotTouched() {
    table.on(
        new WorkItemAssigned(
            UUID.randomUUID(),
            WorkItemType.PRIOR_AUTHORITY,
            applicationId,
            1,
            1,
            UUID.randomUUID(),
            AT),
        2,
        states,
        context);
    table.on(
        new WorkItemUnassigned(
            UUID.randomUUID(), WorkItemType.PRIOR_AUTHORITY, applicationId, 1, 2, AT),
        3,
        states,
        context);

    verifyNoInteractions(states, jdbc);
  }

  @Test
  void givenNoAggregate_whenEventHandled_thenNothingIsWritten() {
    givenAggregate(null);

    table.on(noteCreated(), 1, states, context);

    verifyNoInteractions(jdbc);
  }

  @Test
  void givenAggregateWithoutEvents_whenEventHandled_thenNothingIsWritten() {
    givenAggregate(mock(ApplicationState.class));

    table.on(noteCreated(), 1, states, context);

    verifyNoInteractions(jdbc);
  }

  @Test
  @SuppressWarnings("unchecked")
  void givenStateWithoutContentOrTimestamps_whenEventHandled_thenRowIsWrittenWithNulls() {
    ApplicationState state = mock(ApplicationState.class);
    when(state.getApplicationId()).thenReturn(applicationId);
    givenAggregate(state);
    ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);

    table.on(noteCreated(), 4, states, context);

    verify(jdbc).update(anyString(), row.capture());
    assertThat(row.getValue())
        .containsEntry("applicationId", applicationId)
        .containsEntry("stage", "DRAFT")
        .containsEntry("clientLastName", null)
        .containsEntry("matterTypeCode", null)
        .containsEntry("autoGranted", null)
        .containsEntry("submittedAt", null)
        .containsEntry("version", 4L);
  }

  @Test
  void givenReset_whenCalled_thenTableIsCleared() {
    var operations = mock(JdbcOperations.class);
    when(jdbc.getJdbcOperations()).thenReturn(operations);

    table.reset();

    verify(operations).update("DELETE FROM data_access_read_model.application");
  }

  private NoteCreatedEvent noteCreated() {
    return new NoteCreatedEvent(applicationId, 1, AT);
  }

  private void givenAggregate(ApplicationState state) {
    ApplicationAggregate aggregate = null;
    if (state != null) {
      aggregate = mock(ApplicationAggregate.class);
      when(aggregate.getState()).thenReturn(state);
    }
    when(states.loadEntity(ApplicationAggregate.class, applicationId, context))
        .thenReturn(CompletableFuture.completedFuture(aggregate));
  }
}
