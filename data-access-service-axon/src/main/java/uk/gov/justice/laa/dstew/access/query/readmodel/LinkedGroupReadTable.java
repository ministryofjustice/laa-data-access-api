package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.annotation.SequenceNumber;
import org.axonframework.messaging.eventhandling.replay.annotation.ResetHandler;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupDissolvedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupLeadChangedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberAddedToGroupEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.MemberRemovedFromGroupEvent;

/**
 * Keeps {@code read_model.linked_group} and {@code read_model.linked_group_member} in step with
 * each linked group's stream, patching rows from the events.
 *
 * <p>Each handler first moves the group row's {@code version} to the event's stream sequence
 * number, only if it is greater. If that guard rejects the event, nothing else is written, so the
 * member rows are covered by the same guard. {@code group_version} follows {@code
 * LinkedApplicationGroupEvolve}: incremented on member added, otherwise taken from the event.
 */
@Component
@Namespace(LinkedGroupReadTable.PROCESSING_GROUP)
public class LinkedGroupReadTable {

  public static final String PROCESSING_GROUP = "read-model-linked-group";

  private final NamedParameterJdbcTemplate jdbc;

  public LinkedGroupReadTable(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  @EventHandler
  void on(LinkedApplicationGroupCreatedEvent event, @SequenceNumber long sequence) {
    int applied =
        jdbc.update(
            """
            INSERT INTO read_model.linked_group (
                group_id, lead_application_id, group_version, dissolved,
                created_at, modified_at, version)
            VALUES (:groupId, :leadId, 0, FALSE, :at, :at, :version)
            ON CONFLICT (group_id) DO UPDATE SET
                lead_application_id = excluded.lead_application_id,
                group_version = 0,
                dissolved = FALSE,
                created_at = excluded.created_at,
                modified_at = excluded.modified_at,
                version = excluded.version
            WHERE read_model.linked_group.version < excluded.version
            """,
            params(event.groupId(), event.occurredAt(), sequence)
                .addValue("leadId", event.leadApplicationId()));
    if (applied == 0) {
      return;
    }
    event.memberApplicationIds().forEach(id -> join(event.groupId(), id, event.occurredAt()));
  }

  @EventHandler
  void on(MemberAddedToGroupEvent event, @SequenceNumber long sequence) {
    if (advance(event.groupId(), "group_version = group_version + 1", event.occurredAt(), sequence)
        == 0) {
      return;
    }
    join(event.groupId(), event.memberId(), event.occurredAt());
  }

  @EventHandler
  void on(LinkedApplicationGroupLeadChangedEvent event, @SequenceNumber long sequence) {
    int applied =
        jdbc.update(
            """
            UPDATE read_model.linked_group
            SET lead_application_id = :leadId, group_version = :groupVersion,
                modified_at = :at, version = :version
            WHERE group_id = :groupId AND version < :version
            """,
            params(event.groupId(), event.occurredAt(), sequence)
                .addValue("leadId", event.newLeadApplicationId())
                .addValue("groupVersion", event.groupVersion()));
    if (applied == 0) {
      return;
    }
    jdbc.update(
        """
        UPDATE read_model.linked_group_member SET modified_at = :at
        WHERE group_id = :groupId AND left_at IS NULL
        """,
        params(event.groupId(), event.occurredAt(), sequence));
  }

  @EventHandler
  void on(MemberRemovedFromGroupEvent event, @SequenceNumber long sequence) {
    if (advance(
            event.groupId(),
            "group_version = " + event.groupVersion(),
            event.occurredAt(),
            sequence)
        == 0) {
      return;
    }
    jdbc.update(
        """
        UPDATE read_model.linked_group_member SET left_at = :at, modified_at = :at
        WHERE group_id = :groupId AND application_id = :applicationId
        """,
        params(event.groupId(), event.occurredAt(), sequence)
            .addValue("applicationId", event.memberId()));
  }

  @EventHandler
  void on(LinkedApplicationGroupDissolvedEvent event, @SequenceNumber long sequence) {
    if (advance(
            event.groupId(),
            "dissolved = TRUE, group_version = " + event.groupVersion(),
            event.occurredAt(),
            sequence)
        == 0) {
      return;
    }
    jdbc.update(
        """
        UPDATE read_model.linked_group_member SET left_at = :at, modified_at = :at
        WHERE group_id = :groupId AND left_at IS NULL
        """,
        params(event.groupId(), event.occurredAt(), sequence));
  }

  @ResetHandler
  void reset() {
    jdbc.getJdbcOperations().update("DELETE FROM read_model.linked_group_member");
    jdbc.getJdbcOperations().update("DELETE FROM read_model.linked_group");
  }

  /** Moves the group row to {@code sequence} if newer; returns 0 if the guard rejected it. */
  private int advance(UUID groupId, String assignments, Instant at, long sequence) {
    return jdbc.update(
        "UPDATE read_model.linked_group SET "
            + assignments
            + ", modified_at = :at, version = :version"
            + " WHERE group_id = :groupId AND version < :version",
        params(groupId, at, sequence));
  }

  private void join(UUID groupId, UUID applicationId, Instant at) {
    jdbc.update(
        """
        INSERT INTO read_model.linked_group_member (
            group_id, application_id, joined_at, left_at, modified_at)
        VALUES (:groupId, :applicationId, :at, NULL, :at)
        ON CONFLICT (group_id, application_id) DO UPDATE SET
            joined_at = excluded.joined_at, left_at = NULL, modified_at = excluded.modified_at
        """,
        params(groupId, at, 0).addValue("applicationId", applicationId));
  }

  private static MapSqlParameterSource params(UUID groupId, Instant at, long sequence) {
    return new MapSqlParameterSource()
        .addValue("groupId", groupId)
        .addValue("at", Timestamp.from(at))
        .addValue("version", sequence);
  }
}
