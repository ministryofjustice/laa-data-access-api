package uk.gov.justice.laa.dstew.access.query.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.Timestamp;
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
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityAggregate;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentDeletedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityEvolve;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityState;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthoritySubmittedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.decision.PriorAuthorityDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemType;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemUnassigned;

class PriorAuthorityReadTableTest {

  private static final Instant AT = Instant.parse("2026-12-18T10:00:00Z");

  private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
  private final StateManager states = mock(StateManager.class);
  private final ProcessingContext context = mock(ProcessingContext.class);
  private final PriorAuthorityReadTable table = new PriorAuthorityReadTable(jdbc);

  private final UUID priorAuthorityId = UUID.randomUUID();
  private final UUID applicationId = UUID.randomUUID();

  @Test
  void givenApplicationWorkItem_whenAssignedOrUnassigned_thenPriorAuthorityRowIsNotTouched() {
    table.on(
        new WorkItemAssigned(
            UUID.randomUUID(),
            WorkItemType.APPLICATION,
            priorAuthorityId,
            1,
            1,
            UUID.randomUUID(),
            AT),
        2,
        states,
        context);
    table.on(
        new WorkItemUnassigned(
            UUID.randomUUID(), WorkItemType.APPLICATION, priorAuthorityId, 1, 2, AT),
        3,
        states,
        context);

    verifyNoInteractions(states, jdbc);
  }

  @Test
  void givenNoAggregate_whenEventHandled_thenNothingIsWritten() {
    givenAggregate(null);

    table.on(draftStarted(), 0, states, context);

    verifyNoInteractions(jdbc);
  }

  @Test
  void givenAggregateWithoutEvents_whenEventHandled_thenNothingIsWritten() {
    givenAggregate(new PriorAuthorityState());

    table.on(draftStarted(), 0, states, context);

    verifyNoInteractions(jdbc);
  }

  @Test
  @SuppressWarnings("unchecked")
  void givenDraftState_whenEventHandled_thenRowIsWrittenWithExpectedFieldsAndNulls() {
    PriorAuthorityState state = new PriorAuthorityState();
    PriorAuthorityEvolve.apply(state, draftStarted());
    givenAggregate(state);
    ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);

    table.on(draftStarted(), 0, states, context);

    verify(jdbc).update(anyString(), row.capture());
    assertThat(row.getValue())
        .containsEntry("priorAuthorityId", priorAuthorityId)
        .containsEntry("applicationId", applicationId)
        .containsEntry("priorAuthorityType", "EXPERT")
        .containsEntry("officeCode", "1A001B")
        .containsEntry("status", "DRAFT")
        .containsEntry("decision", null)
        .containsEntry("caseworkerId", null)
        .containsEntry("assignmentVersion", 0L)
        .containsEntry("dataVersion", 0L)
        .containsEntry("schemaVersion", 1)
        .containsEntry("createdAt", Timestamp.from(AT))
        .containsEntry("submittedAt", null)
        .containsEntry("modifiedAt", Timestamp.from(AT))
        .containsEntry("version", 0L);
  }

  @Test
  @SuppressWarnings("unchecked")
  void givenDecidedAndAssignedState_whenAllStreamEventsHandled_thenRowReflectsLatestState() {
    UUID caseworkerId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant updatedAt = AT.plusSeconds(10);
    Instant uploadedAt = AT.plusSeconds(20);
    Instant typeUpdatedAt = AT.plusSeconds(30);
    Instant deletedAt = AT.plusSeconds(40);
    Instant submittedAt = AT.plusSeconds(50);
    Instant assignedAt = AT.plusSeconds(60);
    Instant unassignedAt = AT.plusSeconds(70);
    Instant decidedAt = AT.plusSeconds(80);

    PriorAuthorityState state = new PriorAuthorityState();
    PriorAuthorityEvolve.apply(state, draftStarted());
    PriorAuthorityEvolve.apply(
        state,
        new PriorAuthoritySubmittedEvent(
            priorAuthorityId, applicationId, "EXPERT", 1, 0L, 0L, submittedAt, "FIXED_RATE"));
    PriorAuthorityEvolve.apply(
        state,
        new WorkItemAssigned(
            priorAuthorityId,
            WorkItemType.PRIOR_AUTHORITY,
            applicationId,
            0L,
            1L,
            caseworkerId,
            assignedAt));
    PriorAuthorityEvolve.apply(
        state,
        new PriorAuthorityDecisionMadeEvent(
            priorAuthorityId,
            applicationId,
            "EXPERT",
            1L,
            "GRANTED",
            "Reason",
            null,
            decidedAt,
            decidedAt));
    givenAggregate(state);

    table.on(
        new PriorAuthorityDraftUpdatedEvent(priorAuthorityId, applicationId, updatedAt, null),
        1,
        states,
        context);
    table.on(
        new PriorAuthorityDocumentUploadedEvent(
            priorAuthorityId,
            documentId,
            uploadedAt,
            10L,
            "application/pdf",
            "sum",
            UUID.randomUUID(),
            "CIVIL_APPLY"),
        2,
        states,
        context);
    table.on(
        new PriorAuthorityDocumentTypeUpdatedEvent(
            priorAuthorityId, documentId, "EXPERT_REPORT", typeUpdatedAt, UUID.randomUUID()),
        3,
        states,
        context);
    table.on(
        new PriorAuthorityDocumentDeletedEvent(
            priorAuthorityId, documentId, deletedAt, UUID.randomUUID()),
        4,
        states,
        context);
    table.on(
        new PriorAuthoritySubmittedEvent(
            priorAuthorityId, applicationId, "EXPERT", 1, 0L, 0L, submittedAt, "FIXED_RATE"),
        5,
        states,
        context);
    table.on(
        new WorkItemAssigned(
            priorAuthorityId,
            WorkItemType.PRIOR_AUTHORITY,
            applicationId,
            0L,
            1L,
            caseworkerId,
            assignedAt),
        6,
        states,
        context);
    table.on(
        new WorkItemUnassigned(
            priorAuthorityId, WorkItemType.PRIOR_AUTHORITY, applicationId, 0L, 2L, unassignedAt),
        7,
        states,
        context);
    table.on(
        new PriorAuthorityDecisionMadeEvent(
            priorAuthorityId,
            applicationId,
            "EXPERT",
            1L,
            "GRANTED",
            "Reason",
            null,
            decidedAt,
            decidedAt),
        8,
        states,
        context);

    ArgumentCaptor<Map<String, Object>> row = ArgumentCaptor.forClass(Map.class);
    verify(jdbc, times(8)).update(anyString(), row.capture());
    assertThat(row.getValue())
        .containsEntry("status", "DECIDED")
        .containsEntry("decision", "GRANTED")
        .containsEntry("caseworkerId", caseworkerId)
        .containsEntry("assignmentVersion", 1L)
        .containsEntry("dataVersion", 1L)
        .containsEntry("createdAt", Timestamp.from(AT))
        .containsEntry("submittedAt", Timestamp.from(submittedAt))
        .containsEntry("modifiedAt", Timestamp.from(decidedAt))
        .containsEntry("version", 8L);
  }

  @Test
  void givenReset_whenCalled_thenTableIsCleared() {
    var operations = mock(JdbcOperations.class);
    when(jdbc.getJdbcOperations()).thenReturn(operations);

    table.reset();

    verify(operations).update("DELETE FROM data_access_read_model.prior_authority");
  }

  private PriorAuthorityDraftStartedEvent draftStarted() {
    return new PriorAuthorityDraftStartedEvent(
        priorAuthorityId, applicationId, "EXPERT", 1, AT, "1A001B");
  }

  private void givenAggregate(PriorAuthorityState state) {
    PriorAuthorityAggregate aggregate = null;
    if (state != null) {
      aggregate = mock(PriorAuthorityAggregate.class);
      when(aggregate.getState()).thenReturn(state);
    }
    when(states.loadEntity(PriorAuthorityAggregate.class, priorAuthorityId, context))
        .thenReturn(CompletableFuture.completedFuture(aggregate));
  }
}
