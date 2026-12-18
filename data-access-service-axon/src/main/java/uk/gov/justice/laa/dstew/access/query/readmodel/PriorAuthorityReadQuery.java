package uk.gov.justice.laa.dstew.access.query.readmodel;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadModel;

/** Reads Prior Authority summaries from {@code data_access_read_model.prior_authority}. */
@Component
public class PriorAuthorityReadQuery {

  private final NamedParameterJdbcTemplate jdbc;

  public PriorAuthorityReadQuery(NamedParameterJdbcTemplate jdbc) {
    this.jdbc = jdbc;
  }

  /**
   * Returns all prior authorities linked to the given application IDs, ordered by creation time.
   */
  public List<PriorAuthorityReadModel> findByApplicationIds(Collection<UUID> applicationIds) {
    if (applicationIds.isEmpty()) {
      return List.of();
    }
    return jdbc.query(
        """
        SELECT prior_authority_id, application_id, prior_authority_type, office_code,
               status, decision, caseworker_id, assignment_version, data_version,
               created_at, modified_at
        FROM data_access_read_model.prior_authority
        WHERE application_id IN (:applicationIds)
        ORDER BY created_at, prior_authority_id
        """,
        new MapSqlParameterSource("applicationIds", applicationIds),
        (rs, i) -> priorAuthority(rs));
  }

  private static PriorAuthorityReadModel priorAuthority(ResultSet rs) throws SQLException {
    return PriorAuthorityReadModel.builder()
        .priorAuthorityId(rs.getObject("prior_authority_id", UUID.class))
        .applicationId(rs.getObject("application_id", UUID.class))
        .priorAuthorityType(rs.getString("prior_authority_type"))
        .officeCode(rs.getString("office_code"))
        .status(rs.getString("status"))
        .decision(rs.getString("decision"))
        .caseworkerId(rs.getObject("caseworker_id", UUID.class))
        .assignmentVersion(rs.getLong("assignment_version"))
        .dataVersion(rs.getLong("data_version"))
        .createdAt(instant(rs, "created_at"))
        .modifiedAt(instant(rs, "modified_at"))
        .build();
  }

  private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
    Timestamp value = rs.getTimestamp(column);
    return value == null ? null : value.toInstant();
  }
}
