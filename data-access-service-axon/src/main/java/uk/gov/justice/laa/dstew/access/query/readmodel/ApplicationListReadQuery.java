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

/**
 * Answers the application list from the per-aggregate read tables.
 *
 * <p>Filtering, sorting, counting, paging, and access scope are enforced by the Criteria gateway
 * over {@code data_access_read_model.application}. Linked-group enrichment remains JDBC and is
 * restricted to the returned page IDs.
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
  private final ApplicationListReadGateway gateway;

  public ApplicationListReadQuery(
      NamedParameterJdbcTemplate jdbc, ApplicationListReadGateway gateway) {
    this.jdbc = jdbc;
    this.gateway = gateway;
  }

  /** Returns the requested page and the total matching count. */
  public Page find(FindAllApplicationsQuery query) {
    ApplicationListReadGateway.ReadPage readPage = gateway.find(query, query.accessScope());
    List<ApplicationReadModel> applications = readPage.applications();
    attachGroupLinks(applications);
    var groups = groups(applications);
    return new Page(applications, groups, memberDetails(groups.values()), readPage.total());
  }

  private void attachGroupLinks(List<ApplicationReadModel> page) {
    if (page.isEmpty()) {
      return;
    }
    List<UUID> applicationIds =
        page.stream().map(ApplicationReadModel::getApplicationId).distinct().toList();
    Map<UUID, ApplicationReadModel> applicationsById = new LinkedHashMap<>();
    page.forEach(application -> applicationsById.put(application.getApplicationId(), application));
    jdbc.query(
        """
        SELECT DISTINCT ON (m.application_id)
               m.application_id, g.group_id, g.lead_application_id
        FROM data_access_read_model.linked_group_member m
        JOIN data_access_read_model.linked_group g ON g.group_id = m.group_id
        WHERE m.application_id IN (:applicationIds)
        ORDER BY m.application_id, g.modified_at DESC
        """,
        new MapSqlParameterSource("applicationIds", applicationIds),
        rs -> {
          ApplicationReadModel application =
              applicationsById.get(rs.getObject("application_id", UUID.class));
          UUID applicationId = application.getApplicationId();
          UUID leadId = rs.getObject("lead_application_id", UUID.class);
          application.setLinkedGroupId(rs.getObject("group_id", UUID.class));
          application.setLeadApplicationId(
              leadId == null || leadId.equals(applicationId) ? null : leadId);
        });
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
        FROM data_access_read_model.linked_group g
        JOIN data_access_read_model.linked_group_member m ON m.group_id = g.group_id
        WHERE g.group_id IN (:groupIds)
        ORDER BY g.group_id, m.position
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
        FROM data_access_read_model.application WHERE application_id IN (:ids)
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
