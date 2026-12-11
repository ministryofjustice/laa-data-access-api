package uk.gov.justice.laa.dstew.access.security.opa;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.model.ServiceName;

class OpaPermissionPropertiesTest {

  private final OpaPermissionProperties properties =
      new OpaPermissionProperties(
          "azp",
          Map.of(
              ServiceName.CIVIL_APPLY, Set.of("apply-client", "apply-client-2"),
              ServiceName.CIVIL_DECIDE, Set.of("decide-client")),
          null);

  @Test
  void givenListedClientId_whenResolved_thenReturnsItsApp() {
    assertThat(properties.callingApp("apply-client-2")).contains(ServiceName.CIVIL_APPLY);
    assertThat(properties.callingApp("decide-client")).contains(ServiceName.CIVIL_DECIDE);
  }

  @Test
  void givenUnlistedBlankOrMissingClientId_whenResolved_thenReturnsEmpty() {
    assertThat(properties.callingApp("someone-else")).isEmpty();
    assertThat(properties.callingApp(" ")).isEmpty();
    assertThat(properties.callingApp(null)).isEmpty();
  }

  @Test
  void givenNothingConfigured_whenCreated_thenUsesSafeDefaults() {
    var defaults = new OpaPermissionProperties(null, null, null);

    assertThat(defaults.clientIdClaim()).isEqualTo("azp");
    assertThat(defaults.clientIds()).isEmpty();
    assertThat(defaults.callingApp("anything")).isEmpty();
    assertThat(defaults.opa().baseUrl()).isEqualTo(URI.create("http://localhost:8181"));
    assertThat(defaults.opa().timeout()).isEqualTo(Duration.ofSeconds(2));
  }

  @Test
  void givenBlankClaimName_whenCreated_thenDefaultsToAzp() {
    assertThat(new OpaPermissionProperties(" ", null, null).clientIdClaim()).isEqualTo("azp");
  }

  @Test
  void givenConfiguredOpa_whenCreated_thenKeepsIt() {
    var configured =
        new OpaPermissionProperties(
            "azp",
            null,
            new OpaPermissionProperties.Opa(URI.create("http://opa:8181"), Duration.ofSeconds(5)));

    assertThat(configured.opa().baseUrl()).isEqualTo(URI.create("http://opa:8181"));
    assertThat(configured.opa().timeout()).isEqualTo(Duration.ofSeconds(5));
  }
}
