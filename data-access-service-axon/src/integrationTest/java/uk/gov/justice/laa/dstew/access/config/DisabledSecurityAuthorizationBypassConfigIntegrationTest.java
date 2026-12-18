package uk.gov.justice.laa.dstew.access.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import uk.gov.justice.laa.dstew.access.DataAccessServiceAxonApplication;
import uk.gov.justice.laa.dstew.access.security.EffectiveAuthorizationProvider;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

@Testcontainers
@SpringBootTest(
    classes = DataAccessServiceAxonApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "feature.disable-security=true",
      "ENTRA_ISSUER_URI=" + TestJwtDecoderConfig.ISSUER_URI,
      "ENTRA_AUD=" + TestJwtDecoderConfig.AUDIENCE
    })
class DisabledSecurityAuthorizationBypassConfigIntegrationTest {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @Autowired
  @Qualifier("entra")
  private EffectiveAuthorizationProvider authProvider;

  @Test
  void givenDisabledSecurity_whenHasAppRole_thenReturnsTrue() {
    assertThat(authProvider.hasAppRole("ANY_ROLE")).isTrue();
  }

  @Test
  void givenDisabledSecurity_whenHasAnyAppRole_thenReturnsTrue() {
    assertThat(authProvider.hasAnyAppRole("ROLE_A", "ROLE_B")).isTrue();
  }

  @Test
  void givenDisabledSecurity_whenHasName_thenReturnsTrue() {
    assertThat(authProvider.hasName()).isTrue();
  }
}
