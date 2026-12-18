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
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ApplicationCertificateUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.decision.ApplicationDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftReplacedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ready.ApplicationReadyForManualAssessmentEvent;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemType;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemUnassigned;

/**
 * Keeps {@code data_access_read_model.application} in step with each Application's stream.
 *
 * <p>Every handled event remaps the whole row from the loaded aggregate and stamps it with the
 * triggering event's stream sequence number. A write only applies if that number is greater than
 * the row's {@code version}, so redelivered and replayed events are no-ops and the row converges on
 * the aggregate whatever order handlers run in. Only this stream's events write the row.
 *
 * <p>No {@code @SequencingPolicy}: Axon's default orders events per stream, so different
 * Applications are processed in parallel across segments.
 */
@Component
@Namespace(ApplicationReadTable.PROCESSING_GROUP)
public class ApplicationReadTable {

  public static final String PROCESSING_GROUP = "read-model-application";

  private static final String UPSERT =
      """
      INSERT INTO data_access_read_model.application (
          application_id, stage, status, office_code, laa_reference,
          client_first_name, client_last_name, client_date_of_birth, matter_type_code,
          auto_granted, caseworker_id, assignment_version, application_version,
          application_data_version, schema_version, created_at, submitted_at, modified_at, version)
      VALUES (
          :applicationId, :stage, :status, :officeCode, :laaReference,
          :clientFirstName, :clientLastName, :clientDateOfBirth, :matterTypeCode,
          :autoGranted, :caseworkerId, :assignmentVersion, :applicationVersion,
          :applicationDataVersion, :schemaVersion, :createdAt, :submittedAt, :modifiedAt, :version)
      ON CONFLICT (application_id) DO UPDATE SET
          stage = excluded.stage,
          status = excluded.status,
          office_code = excluded.office_code,
          laa_reference = excluded.laa_reference,
          client_first_name = excluded.client_first_name,
          client_last_name = excluded.client_last_name,
          client_date_of_birth = excluded.client_date_of_birth,
          matter_type_code = excluded.matter_type_code,
          auto_granted = excluded.auto_granted,
          caseworker_id = excluded.caseworker_id,
          assignment_version = excluded.assignment_version,
          application_version = excluded.application_version,
          application_data_version = excluded.application_data_version,
          schema_version = excluded.schema_version,
          created_at = excluded.created_at,
          submitted_at = excluded.submitted_at,
          modified_at = excluded.modified_at,
          version = excluded.version
      WHERE data_access_read_model.application.version < excluded.version
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public ApplicationReadTable(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @EventHandler
  void on(
      ApplicationDraftStartedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationDraftCreatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationDraftReplacedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationCreatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationUpdatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationDecisionMadeEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationCertificateUpdatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationReadyForManualAssessmentEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      NoteCreatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      ApplicationDocumentUploadedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.applicationId(), sequence, states, context);
  }

  @EventHandler
  void on(
      WorkItemAssigned event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    if (event.workItemType() == WorkItemType.APPLICATION) {
      remap(event.workItemId(), sequence, states, context);
    }
  }

  @EventHandler
  void on(
      WorkItemUnassigned event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    if (event.workItemType() == WorkItemType.APPLICATION) {
      remap(event.workItemId(), sequence, states, context);
    }
  }

  @ResetHandler
  void reset() {
    jdbc.getJdbcOperations().update("DELETE FROM data_access_read_model.application");
  }

  private void remap(
      UUID applicationId, long sequence, StateManager states, ProcessingContext context) {
    ApplicationAggregate aggregate =
        states.loadEntity(ApplicationAggregate.class, applicationId, context).join();
    if (aggregate == null || aggregate.getState().getApplicationId() == null) {
      return;
    }
    jdbc.update(UPSERT, row(aggregate.getState(), sequence));
  }

  private static Map<String, @Nullable Object> row(ApplicationState state, long sequence) {
    var content = state.content().orElse(null);
    var client = content == null ? null : content.client();
    Map<String, @Nullable Object> row = new HashMap<>();
    row.put("applicationId", state.getApplicationId());
    row.put("stage", state.isSubmissionRecorded() ? "SUBMITTED" : "DRAFT");
    row.put("status", state.getStatus());
    row.put("officeCode", state.getOfficeCode());
    row.put("laaReference", state.getLaaReference());
    row.put("clientFirstName", client == null ? null : client.getFirstName());
    row.put("clientLastName", client == null ? null : client.getLastName());
    row.put("clientDateOfBirth", client == null ? null : client.getDateOfBirth());
    row.put("matterTypeCode", content == null ? null : content.matterTypeCode());
    row.put("autoGranted", state.getAutoGranted() == null ? null : state.getAutoGranted().name());
    row.put("caseworkerId", state.getCaseworkerId());
    row.put("assignmentVersion", state.getAssignmentVersion());
    row.put("applicationVersion", state.getApplicationVersion());
    row.put("applicationDataVersion", state.getApplicationDataVersion());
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
