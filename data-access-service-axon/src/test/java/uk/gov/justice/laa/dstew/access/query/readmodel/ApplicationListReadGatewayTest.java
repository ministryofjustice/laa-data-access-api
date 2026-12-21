package uk.gov.justice.laa.dstew.access.query.readmodel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatNullPointerException;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

import java.util.Set;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;

class ApplicationListReadGatewayTest {

  @Test
  void emptyOfficeScopeReturnsNoRowsWithoutCallingTheRepository() {
    ApplicationListReadTableRepository repository = mock(ApplicationListReadTableRepository.class);
    var gateway = new ApplicationListReadGateway(repository);
    var query = query(new OfficeCodeReadAccessScope(Set.of()));

    var page = gateway.find(query, query.accessScope());

    assertThat(page.applications()).isEmpty();
    assertThat(page.total()).isZero();
    verifyNoInteractions(repository);
  }

  @Test
  void missingScopeIsRejectedAtTheGateway() {
    var gateway = new ApplicationListReadGateway(mock(ApplicationListReadTableRepository.class));

    assertThatNullPointerException()
        .isThrownBy(() -> gateway.find(query(new OfficeCodeReadAccessScope(Set.of("A"))), null));
  }

  private static FindAllApplicationsQuery query(OfficeCodeReadAccessScope scope) {
    return new FindAllApplicationsQuery(
        null, null, null, null, null, null, null, null, null, 1, 10, scope);
  }
}
