package uk.gov.justice.laa.dstew.access.query.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupAggregate;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupDissolvedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupEvolve;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupState;

class LinkedGroupReadTableTest {

  private static final Instant AT = Instant.parse("2026-12-18T10:00:00Z");

  private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
  private final StateManager states = mock(StateManager.class);
  private final ProcessingContext context = mock(ProcessingContext.class);
  private final LinkedGroupReadTable table = new LinkedGroupReadTable(jdbc);

  private final UUID groupId = UUID.randomUUID();
  private final UUID lead = UUID.randomUUID();
  private final UUID member = UUID.randomUUID();
  private final LinkedApplicationGroupCreatedEvent created =
      new LinkedApplicationGroupCreatedEvent(groupId, lead, List.of(lead, member), AT);

  @Test
  void givenNoAggregate_whenEventHandled_thenNothingIsWritten() {
    givenAggregate(null);

    table.on(created, 0, states, context);

    verifyNoInteractions(jdbc);
  }

  @Test
  void givenAggregateWithoutEvents_whenEventHandled_thenNothingIsWritten() {
    givenAggregate(new LinkedApplicationGroupState());

    table.on(created, 0, states, context);

    verifyNoInteractions(jdbc);
  }

  @Test
  void givenRowAheadOfEvent_whenEventHandled_thenMembersAreNotReplaced() {
    givenAggregate(createdState());
    when(jdbc.update(
            contains("INSERT INTO data_access_read_model.linked_group "),
            any(MapSqlParameterSource.class)))
        .thenReturn(0);

    table.on(created, 0, states, context);

    verify(jdbc, never()).update(contains("DELETE"), any(MapSqlParameterSource.class));
    verify(jdbc, never()).batchUpdate(anyString(), any(MapSqlParameterSource[].class));
  }

  @Test
  void givenDissolvedGroup_whenEventHandled_thenRowIsMarkedAndMembersAreCleared() {
    var state = createdState();
    Instant dissolvedAt = AT.plusSeconds(60);
    var dissolved =
        new LinkedApplicationGroupDissolvedEvent(
            groupId, lead, member, List.of(lead, member), 1, dissolvedAt);
    LinkedApplicationGroupEvolve.apply(state, dissolved);
    givenAggregate(state);
    var groupParams = ArgumentCaptor.forClass(MapSqlParameterSource.class);
    when(jdbc.update(
            contains("INSERT INTO data_access_read_model.linked_group "), groupParams.capture()))
        .thenReturn(1);

    table.on(dissolved, 3, states, context);

    assertThat(groupParams.getValue().getValue("dissolved")).isEqualTo(true);
    assertThat(groupParams.getValue().getValue("createdAt")).isEqualTo(Timestamp.from(AT));
    assertThat(groupParams.getValue().getValue("modifiedAt"))
        .isEqualTo(Timestamp.from(dissolvedAt));
    assertThat(groupParams.getValue().getValue("version")).isEqualTo(3L);
    verify(jdbc)
        .update(
            contains("DELETE FROM data_access_read_model.linked_group_member"),
            any(MapSqlParameterSource.class));
    verify(jdbc).batchUpdate(anyString(), eq(new MapSqlParameterSource[0]));
  }

  private LinkedApplicationGroupState createdState() {
    var state = new LinkedApplicationGroupState();
    LinkedApplicationGroupEvolve.apply(state, created);
    return state;
  }

  private void givenAggregate(LinkedApplicationGroupState state) {
    LinkedApplicationGroupAggregate aggregate = null;
    if (state != null) {
      aggregate = mock(LinkedApplicationGroupAggregate.class);
      when(aggregate.getState()).thenReturn(state);
    }
    when(states.loadEntity(LinkedApplicationGroupAggregate.class, groupId, context))
        .thenReturn(CompletableFuture.completedFuture(aggregate));
  }
}
