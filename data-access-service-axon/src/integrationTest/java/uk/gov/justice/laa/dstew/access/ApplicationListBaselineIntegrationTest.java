package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;

import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import uk.gov.justice.laa.dstew.access.query.readmodel.ApplicationListReadQuery;

class ApplicationListBaselineIntegrationTest extends BaseIntegrationTest {
  @Autowired private NamedParameterJdbcTemplate jdbc;
  @Autowired private ApplicationListReadQuery listQuery;

  @Test
  void fixedRequestsHaveTheRecordedBehaviour() {
    ApplicationListBaseline.seed(jdbc);
    for (var testCase : ApplicationListBaseline.cases()) {
      testCase.assertResult(listQuery.find(testCase.query()));
    }
    for (var testCase : ApplicationListBaseline.failureCases()) {
      testCase.assertResult(catchThrowable(() -> listQuery.find(testCase.query())));
    }
    var scoped = listQuery.find(ApplicationListBaseline.cases().get(1).query());
    assertThat(scoped.groupsById().get(ApplicationListBaseline.GROUP).getMemberIds())
        .containsExactly(ApplicationListBaseline.LEAD, ApplicationListBaseline.MEMBER);
    assertThat(scoped.memberDetails().keySet())
        .containsExactlyInAnyOrderElementsOf(
            List.of(ApplicationListBaseline.LEAD, ApplicationListBaseline.MEMBER));
    var unrestricted = listQuery.find(ApplicationListBaseline.cases().getFirst().query());
    assertThat(unrestricted.groupsById()).containsOnlyKeys(ApplicationListBaseline.GROUP);
    assertThat(
            unrestricted.applications().stream()
                .filter(row -> row.getApplicationId().equals(ApplicationListBaseline.MEMBER))
                .findFirst()
                .orElseThrow()
                .getLeadApplicationId())
        .isEqualTo(ApplicationListBaseline.LEAD);
  }
}
