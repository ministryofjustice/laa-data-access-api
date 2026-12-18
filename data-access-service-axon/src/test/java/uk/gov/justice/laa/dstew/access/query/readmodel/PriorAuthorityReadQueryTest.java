package uk.gov.justice.laa.dstew.access.query.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadModel;

class PriorAuthorityReadQueryTest {

  private final NamedParameterJdbcTemplate jdbc = mock(NamedParameterJdbcTemplate.class);
  private final PriorAuthorityReadQuery query = new PriorAuthorityReadQuery(jdbc);

  @Test
  void givenEmptyApplicationIds_whenQueried_thenSkipsDatabase() {
    assertThat(query.findByApplicationIds(List.of())).isEmpty();
    verifyNoInteractions(jdbc);
  }

  @Test
  @SuppressWarnings("unchecked")
  void givenRowWithNullAndNonNullTimestamps_whenQueried_thenMapsFields() throws Exception {
    UUID priorAuthorityId = UUID.randomUUID();
    UUID applicationId = UUID.randomUUID();
    Instant createdAt = Instant.parse("2026-12-18T10:00:00Z");

    ResultSet rs = mock(ResultSet.class);
    when(rs.getObject("prior_authority_id", UUID.class)).thenReturn(priorAuthorityId);
    when(rs.getObject("application_id", UUID.class)).thenReturn(applicationId);
    when(rs.getString("prior_authority_type")).thenReturn("EXPERT");
    when(rs.getString("office_code")).thenReturn("1A001B");
    when(rs.getString("status")).thenReturn("DRAFT");
    when(rs.getString("decision")).thenReturn(null);
    when(rs.getObject("caseworker_id", UUID.class)).thenReturn(null);
    when(rs.getLong("assignment_version")).thenReturn(0L);
    when(rs.getLong("data_version")).thenReturn(0L);
    when(rs.getTimestamp("created_at")).thenReturn(Timestamp.from(createdAt));
    when(rs.getTimestamp("modified_at")).thenReturn(null);

    when(jdbc.query(anyString(), any(MapSqlParameterSource.class), any(RowMapper.class)))
        .thenAnswer(
            invocation -> {
              RowMapper<PriorAuthorityReadModel> mapper = invocation.getArgument(2);
              return List.of(mapper.mapRow(rs, 0));
            });

    assertThat(query.findByApplicationIds(List.of(applicationId)))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
              assertThat(row.getApplicationId()).isEqualTo(applicationId);
              assertThat(row.getCreatedAt()).isEqualTo(createdAt);
              assertThat(row.getModifiedAt()).isNull();
            });
  }
}
