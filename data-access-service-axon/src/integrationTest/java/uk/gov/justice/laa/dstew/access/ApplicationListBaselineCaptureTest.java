package uk.gov.justice.laa.dstew.access;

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
    ApplicationListBaseline.seed(jdbc);
    jdbc.getJdbcTemplate().execute("ANALYZE data_access_read_model.application");
    jdbc.getJdbcTemplate().execute("ANALYZE data_access_read_model.linked_group");
    jdbc.getJdbcTemplate().execute("ANALYZE data_access_read_model.linked_group_member");
    ApplicationListCapture.instance().writeBaseline(listQuery, entityManager);
  }
}
