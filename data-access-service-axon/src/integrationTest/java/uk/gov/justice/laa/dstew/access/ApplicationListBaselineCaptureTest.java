package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadQuery;

@Import(ApplicationListCapture.Configuration.class)
class ApplicationListBaselineCaptureTest extends BaseIntegrationTest {
  @Autowired private NamedParameterJdbcTemplate jdbc;
  @Autowired private ApplicationListReadQuery listQuery;
  @Autowired private EntityManager entityManager;

  @Test
  void captureBaseline() throws Exception {
    PgWireObservation.start();
    jdbc.getJdbcTemplate().queryForObject("SELECT 1", Integer.class);
    jdbc.getJdbcTemplate().queryForObject("SELECT 2", Integer.class);
    var probe = PgWireObservation.finish();
    assertThat(probe.sent()).isEqualTo(2);
    assertThat(probe.ready()).isEqualTo(2);
    assertThat(probe.flushes()).isZero();
    assertThat(probe.maxInFlight()).isEqualTo(1);
    ApplicationListBaseline.seed(jdbc);
    jdbc.getJdbcTemplate().execute("ANALYZE data_access_read_model.application");
    jdbc.getJdbcTemplate().execute("ANALYZE data_access_read_model.linked_group");
    jdbc.getJdbcTemplate().execute("ANALYZE data_access_read_model.linked_group_member");
    ApplicationListCapture.instance().verifyCriteriaReplay(jdbc, entityManager);
    ApplicationListCapture.instance().writeBaseline(listQuery);
  }
}
