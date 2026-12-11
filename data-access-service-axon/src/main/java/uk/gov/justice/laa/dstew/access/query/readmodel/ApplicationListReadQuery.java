package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.application.LinkedApplicationMemberDetails;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadModel;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;

/**
 * Answers the application list from the per-aggregate read tables.
 *
 * <p>Every filter and the office scope are on {@code read_model.application}. The group link,
 * the lead and the latest group change come from joins to the group tables for the page.
 */
@Component
public class ApplicationListReadQuery {

  /** A page of list rows, not yet hydrated with content, with their groups and members. */
  public record Page(
      List<ApplicationReadModel> applications,
      Map<UUID, LinkedApplicationGroupReadModel> groupsById,
      Map<UUID, LinkedApplicationMemberDetails> memberDetails,
      long total) {}

  private final NamedParameterJdbcTemplate jdbc;

  public ApplicationListReadQuery(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /** Returns the requested page and the total matching count. */
  public Page find(FindAllApplicationsQuery query) {
    var params = new MapSqlParameterSource();
    String where = where(query, params);
    if (where == null) {
      return new Page(List.of(), Map.of(), Map.of(), 0);
    }
    Long total =
        jdbc.queryForObject(
            "SELECT count(*) FROM read_model.application a WHERE " + where, params, Long.class);

    params
        .addValue("limit", query.pageSize())
        .addValue("offset", (long) (Math.max(1, query.page()) - 1) * query.pageSize());
    List<ApplicationReadModel> applications =
        jdbc.query(
            """
            SELECT a.application_id, a.status, a.office_code, a.caseworker_id,
                   a.assignment_version, a.application_version, a.application_data_version,
                   a.schema_version, a.created_at, a.submitted_at,
                   GREATEST(a.modified_at, h.group_modified_at) AS last_updated,
                   m.group_id, g.lead_application_id
            FROM read_model.application a
            LEFT JOIN LATERAL (
                SELECT max(modified_at) AS group_modified_at
                FROM read_model.linked_group_member
                WHERE application_id = a.application_id) h ON TRUE
            LEFT JOIN LATERAL (
                SELECT group_id FROM read_model.linked_group_member
                WHERE application_id = a.application_id AND left_at IS NULL
                ORDER BY joined_at DESC LIMIT 1) m ON TRUE
            LEFT JOIN read_model.linked_group g ON g.group_id = m.group_id
            WHERE\s"""
                + where
                + " ORDER BY "
                + order(query)
                + ", a.application_id ASC LIMIT :limit OFFSET :offset",
            params,
            (rs, i) -> application(rs));

    var groups = groups(applications);
    return new Page(applications, groups, memberDetails(groups.values()), total);
  }

  private static @Nullable String where(FindAllApplicationsQuery query, MapSqlParameterSource p) {
    List<String> clauses = new ArrayList<>();
    clauses.add("a.stage = 'SUBMITTED'");
    if (query.accessScope() instanceof OfficeCodeReadAccessScope office) {
      if (office.permittedOfficeCodes().isEmpty()) {
        return null;
      }
      clauses.add("a.office_code IN (:officeCodes)");
      p.addValue("officeCodes", office.permittedOfficeCodes());
    }
    add(clauses, p, "a.status = :status", "status", query.status());
    add(clauses, p, "a.laa_reference = :laaReference", "laaReference", query.laaReference());
    add(
        clauses,
        p,
        "a.matter_type_code = :matterTypeCode",
        "matterTypeCode",
        query.matterTypeCode());
    add(
        clauses,
        p,
        "lower(a.client_first_name) LIKE :firstName",
        "firstName",
        query.clientFirstName() == null ? null : query.clientFirstName().toLowerCase() + "%");
    add(
        clauses,
        p,
        "lower(a.client_last_name) LIKE :lastName",
        "lastName",
        query.clientLastName() == null ? null : query.clientLastName().toLowerCase() + "%");
    add(clauses, p, "a.client_date_of_birth = :dob", "dob", query.clientDateOfBirth());
    add(
        clauses,
        p,
        "a.auto_granted = :autoGranted",
        "autoGranted",
        query.autoGranted() == null ? null : query.autoGranted().name());
    return String.join(" AND ", clauses);
  }

  private static void add(
      List<String> clauses,
      MapSqlParameterSource params,
      String clause,
      String name,
      @Nullable Object value) {
    if (value != null) {
      clauses.add(clause);
      params.addValue(name, value);
    }
  }

  private static String order(FindAllApplicationsQuery query) {
    String column =
        "LAST_UPDATED_DATE".equalsIgnoreCase(query.sortBy()) ? "last_updated" : "a.submitted_at";
    return column + ("DESC".equalsIgnoreCase(query.orderBy()) ? " DESC" : " ASC");
  }

  private static ApplicationReadModel application(ResultSet rs) throws SQLException {
    UUID applicationId = rs.getObject("application_id", UUID.class);
    UUID groupId = rs.getObject("group_id", UUID.class);
    UUID leadId = rs.getObject("lead_application_id", UUID.class);
    return ApplicationReadModel.builder()
        .applicationId(applicationId)
        .status(rs.getString("status"))
        .officeCode(rs.getString("office_code"))
        .caseworkerId(rs.getObject("caseworker_id", UUID.class))
        .assignmentVersion(rs.getLong("assignment_version"))
        .applicationVersion(rs.getLong("application_version"))
        .applicationDataVersion(rs.getLong("application_data_version"))
        .schemaVersion(rs.getInt("schema_version"))
        .createdAt(instant(rs, "created_at"))
        .submittedAt(instant(rs, "submitted_at"))
        .modifiedAt(instant(rs, "last_updated"))
        .linkedGroupId(groupId)
        .leadApplicationId(leadId == null || leadId.equals(applicationId) ? null : leadId)
        .uploadedDocuments(List.of())
        .build();
  }

  private Map<UUID, LinkedApplicationGroupReadModel> groups(List<ApplicationReadModel> page) {
    List<UUID> groupIds =
        page.stream()
            .map(ApplicationReadModel::getLinkedGroupId)
            .filter(java.util.Objects::nonNull)
            .distinct()
            .toList();
    if (groupIds.isEmpty()) {
      return Map.of();
    }
    Map<UUID, LinkedApplicationGroupReadModel> groups = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT g.group_id, g.lead_application_id, g.group_version, g.created_at, g.modified_at,
               m.application_id
        FROM read_model.linked_group g
        JOIN read_model.linked_group_member m ON m.group_id = g.group_id AND m.left_at IS NULL
        WHERE g.group_id IN (:groupIds)
        ORDER BY g.group_id, m.joined_at, m.application_id
        """,
        new MapSqlParameterSource("groupIds", groupIds),
        rs -> {
          UUID groupId = rs.getObject("group_id", UUID.class);
          var group = groups.get(groupId);
          if (group == null) {
            group =
                LinkedApplicationGroupReadModel.builder()
                    .groupId(groupId)
                    .leadApplicationId(rs.getObject("lead_application_id", UUID.class))
                    .version(rs.getLong("group_version"))
                    .createdAt(instant(rs, "created_at"))
                    .modifiedAt(instant(rs, "modified_at"))
                    .memberIds(new ArrayList<>())
                    .build();
            groups.put(groupId, group);
          }
          group.getMemberIds().add(rs.getObject("application_id", UUID.class));
        });
    return groups;
  }

  private Map<UUID, LinkedApplicationMemberDetails> memberDetails(
      Collection<LinkedApplicationGroupReadModel> groups) {
    List<UUID> memberIds =
        groups.stream().flatMap(group -> group.getMemberIds().stream()).distinct().toList();
    if (memberIds.isEmpty()) {
      return Map.of();
    }
    Map<UUID, LinkedApplicationMemberDetails> details = new LinkedHashMap<>();
    jdbc.query(
        """
        SELECT application_id, laa_reference, status, client_first_name, client_last_name
        FROM read_model.application WHERE application_id IN (:ids)
        """,
        new MapSqlParameterSource("ids", memberIds),
        rs -> {
          details.put(
              rs.getObject("application_id", UUID.class),
              new LinkedApplicationMemberDetails(
                  rs.getString("laa_reference"),
                  rs.getString("status"),
                  rs.getString("client_first_name"),
                  rs.getString("client_last_name")));
        });
    for (UUID memberId : memberIds) {
      var member = details.get(memberId);
      if (member == null
          || member.laaReference() == null
          || member.clientFirstName() == null
          || member.clientLastName() == null) {
        throw new IllegalStateException(
            "Linked application read-table details are incomplete for " + memberId);
      }
    }
    return details;
  }

  private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }
}
