package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.ProcessingContext;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.annotation.SequenceNumber;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.axonframework.modelling.StateManager;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupAggregate;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupDissolvedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupLeadChangedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupState;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberAddedToGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberRemovedFromGroupEvent;

/**
 * Keeps {@code data_access_read_model.linked_group} and {@code data_access_read_model.linked_group_member} in step with
 * each linked group's stream.
 *
 * <p>Every handled event remaps the group from the loaded aggregate, as {@link
 * ApplicationReadTable} does for applications. The group row is upserted and stamped with the
 * triggering event's stream sequence number, only if that is greater than the row's {@code
 * version}. If the guard rejects the event, the member rows are left alone too; otherwise they are
 * replaced with the aggregate's current members. A dissolved group keeps its row, marked {@code
 * dissolved}, with no member rows. Only this stream's events write these tables.
 *
 * <p>{@code created_at} and {@code modified_at} come from the aggregate state itself, so every
 * field on the row reflects the same state regardless of which event triggered the remap.
 */
@Component
@Namespace(LinkedGroupReadTable.PROCESSING_GROUP)
public class LinkedGroupReadTable {

  public static final String PROCESSING_GROUP = "read-model-linked-group";

  private static final String UPSERT_GROUP =
      """
      INSERT INTO data_access_read_model.linked_group (
          group_id, lead_application_id, group_version, dissolved, created_at, modified_at, version)
      VALUES (:groupId, :leadId, :groupVersion, :dissolved, :createdAt, :modifiedAt, :version)
      ON CONFLICT (group_id) DO UPDATE SET
          lead_application_id = excluded.lead_application_id,
          group_version = excluded.group_version,
          dissolved = excluded.dissolved,
          created_at = excluded.created_at,
          modified_at = excluded.modified_at,
          version = excluded.version
      WHERE data_access_read_model.linked_group.version < excluded.version
      """;

  private static final String INSERT_MEMBER =
      """
      INSERT INTO data_access_read_model.linked_group_member (group_id, application_id, position)
      VALUES (:groupId, :applicationId, :position)
      ON CONFLICT (group_id, application_id) DO NOTHING
      """;

  private final NamedParameterJdbcTemplate jdbc;

  public LinkedGroupReadTable(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @EventHandler
  void on(
      LinkedApplicationGroupCreatedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.groupId(), sequence, states, context);
  }

  @EventHandler
  void on(
      MemberAddedToGroupEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.groupId(), sequence, states, context);
  }

  @EventHandler
  void on(
      LinkedApplicationGroupLeadChangedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.groupId(), sequence, states, context);
  }

  @EventHandler
  void on(
      MemberRemovedFromGroupEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.groupId(), sequence, states, context);
  }

  @EventHandler
  void on(
      LinkedApplicationGroupDissolvedEvent event,
      @SequenceNumber long sequence,
      StateManager states,
      ProcessingContext context) {
    remap(event.groupId(), sequence, states, context);
  }

  @ResetHandler
  void reset() {
    jdbc.getJdbcOperations().update("DELETE FROM data_access_read_model.linked_group_member");
    jdbc.getJdbcOperations().update("DELETE FROM data_access_read_model.linked_group");
  }

  private void remap(
      UUID groupId, long sequence, StateManager states, ProcessingContext context) {
    LinkedApplicationGroupAggregate aggregate =
        states.loadEntity(LinkedApplicationGroupAggregate.class, groupId, context).join();
    if (aggregate == null || aggregate.getState().getGroupId() == null) {
      return;
    }
    LinkedApplicationGroupState state = aggregate.getState();
    int applied =
        jdbc.update(
            UPSERT_GROUP,
            new MapSqlParameterSource()
                .addValue("groupId", groupId)
                .addValue("leadId", state.getLeadApplicationId())
                .addValue("groupVersion", state.getGroupVersion())
                .addValue("dissolved", state.isDissolved())
                .addValue("createdAt", Timestamp.from(state.getCreatedAt()))
                .addValue("modifiedAt", Timestamp.from(state.getModifiedAt()))
                .addValue("version", sequence));
    if (applied == 0) {
      return;
    }
    jdbc.update(
        "DELETE FROM data_access_read_model.linked_group_member WHERE group_id = :groupId",
        new MapSqlParameterSource("groupId", groupId));
    List<UUID> members = state.memberIdsOrEmpty();
    jdbc.batchUpdate(
        INSERT_MEMBER,
        IntStream.range(0, members.size())
            .mapToObj(
                i ->
                    new MapSqlParameterSource()
                        .addValue("groupId", groupId)
                        .addValue("applicationId", members.get(i))
                        .addValue("position", i))
            .toArray(MapSqlParameterSource[]::new));
  }
}
