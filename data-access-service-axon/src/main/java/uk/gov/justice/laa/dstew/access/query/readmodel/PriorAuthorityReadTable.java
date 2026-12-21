package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.annotation.SequenceNumber;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.axonframework.modelling.StateManager;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityAggregate;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentDeletedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentTypeUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityState;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthoritySubmittedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.decision.PriorAuthorityDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemType;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemUnassigned;

/**
 * Keeps {@code data_access_read_model.prior_authority} in step with each Prior Authority's stream.
 *
 * <p>Every handled event remaps the whole row from the loaded aggregate and stamps it with the
 * triggering event's stream sequence number. A write only applies if that number is greater than
 * the row's {@code version}, so redelivered and replayed events are no-ops and the row converges on
 * the aggregate whatever order handlers run in. Only this stream's events write the row.
 */
@Component
@Namespace(PriorAuthorityReadTable.PROCESSING_GROUP)
public class PriorAuthorityReadTable {

  public static final String PROCESSING_GROUP = "read-model-prior-authority";

  private static final String UPSERT =
      """
      INSERT INTO data_access_read_model.prior_authority (
          prior_authority_id, application_id, prior_authority_type, office_code,
          status, decision, caseworker_id, assignment_version, data_version,
          schema_version, created_at, submitted_at, modified_at, version)
      VALUES (
          :priorAuthorityId, :applicationId, :priorAuthorityType, :officeCode,
          :status, :decision, :caseworkerId, :assignmentVersion, :dataVersion,
          :schemaVersion, :createdAt, :submittedAt, :modifiedAt, :version)
      ON CONFLICT (prior_authority_id) DO UPDATE SET
          application_id = excluded.application_id,
          prior_authority_type = excluded.prior_authority_type,
          office_code = excluded.office_code,
          status = excluded.status,
          decision = excluded.decision,
          caseworker_id = excluded.caseworker_id,
          assignment_version = excluded.assignment_version,
          data_version = excluded.data_version,
          schema_version = excluded.schema_version,
          created_at = excluded.created_at,
          submitted_at = excluded.submitted_at,
          modified_at = excluded.modified_at,
          version = excluded.version
      WHERE data_access_read_model.prior_authority.version < excluded.version
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public PriorAuthorityReadTable(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @EventHandler
  void on(
      PriorAuthorityDraftStartedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.priorAuthorityId(), sequence, states, context);
  }

  @EventHandler
  void on(
      PriorAuthorityDraftUpdatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.priorAuthorityId(), sequence, states, context);
  }

  @EventHandler
  void on(
      PriorAuthoritySubmittedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.priorAuthorityId(), sequence, states, context);
  }

  @EventHandler
  void on(
      PriorAuthorityDecisionMadeEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.priorAuthorityId(), sequence, states, context);
  }

  @EventHandler
  void on(
      PriorAuthorityDocumentUploadedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.priorAuthorityId(), sequence, states, context);
  }

  @EventHandler
  void on(
      PriorAuthorityDocumentDeletedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.priorAuthorityId(), sequence, states, context);
  }

  @EventHandler
  void on(
      PriorAuthorityDocumentTypeUpdatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.priorAuthorityId(), sequence, states, context);
  }

  @EventHandler
  void on(
      WorkItemAssigned event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    if (event.workItemType() == WorkItemType.PRIOR_AUTHORITY) {
      remap(event.workItemId(), sequence, states, context);
    }
  }

  @EventHandler
  void on(
      WorkItemUnassigned event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    if (event.workItemType() == WorkItemType.PRIOR_AUTHORITY) {
      remap(event.workItemId(), sequence, states, context);
    }
  }

  @ResetHandler
  void reset() {
    jdbc.getJdbcOperations().update("DELETE FROM data_access_read_model.prior_authority");
  }

  private void remap(
      UUID priorAuthorityId, long sequence, StateManager states, ProcessingContext context) {
    PriorAuthorityAggregate aggregate =
        states.loadEntity(PriorAuthorityAggregate.class, priorAuthorityId, context).join();
    if (aggregate == null || aggregate.getState().getPriorAuthorityId() == null) {
      return;
    }
    jdbc.update(UPSERT, row(aggregate.getState(), sequence));
  }

  private static Map<String, @Nullable Object> row(PriorAuthorityState state, long sequence) {
    Map<String, @Nullable Object> row = new HashMap<>();
    row.put("priorAuthorityId", state.getPriorAuthorityId());
    row.put("applicationId", state.getApplicationId());
    row.put("priorAuthorityType", state.getPriorAuthorityType());
    row.put("officeCode", state.getOfficeCode());
    row.put("status", state.status().name());
    row.put("decision", state.getDecision());
    row.put("caseworkerId", state.getCaseworkerId());
    row.put("assignmentVersion", state.getAssignmentVersion());
    row.put("dataVersion", state.getDataVersion());
    row.put("schemaVersion", state.getSchemaVersion());
    row.put("createdAt", timestamp(state.getCreatedAt()));
    row.put("submittedAt", timestamp(state.getSubmittedAt()));
    row.put("modifiedAt", timestamp(state.getModifiedAt()));
    row.put("version", sequence);
    return row;
  }

  private static @Nullable Timestamp timestamp(@Nullable Instant instant) {
    return instant == null ? null : Timestamp.from(instant);
  }
}
