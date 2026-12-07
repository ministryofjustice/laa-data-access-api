package uk.gov.justice.laa.dstew.access.security;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.model.ServiceName;

class EndpointPermissionPolicyTest {

  private final EndpointPermissionPolicy policy =
      new EndpointPermissionPolicy(
          new EndpointPermissionProperties(
              Map.of(
                  "CM_AAU", Set.of("getPriorAuthority", "getApplications"),
                  "CM_AAP", Set.of("getPriorAuthority"),
                  "CD_AAU", Set.of("makeDecision")),
              Set.of("getSdsHealth"),
              null,
              Map.of(ServiceName.CIVIL_MANAGE, Set.of("manage-client", "manage-client-2"))));

  @Test
  void givenConfiguredClientId_whenResolved_thenReturnsApp() {
    assertThat(policy.callingApp("manage-client-2")).contains(ServiceName.CIVIL_MANAGE);
  }

  @Test
  void givenUnknownBlankOrMissingClientId_whenResolved_thenReturnsEmpty() {
    assertThat(policy.callingApp("other")).isEmpty();
    assertThat(policy.callingApp(" ")).isEmpty();
    assertThat(policy.callingApp(null)).isEmpty();
  }

  @Test
  void givenNoClaimConfigured_whenRead_thenDefaultsToAzp() {
    assertThat(policy.clientIdClaim()).isEqualTo("azp");
  }

  @Test
  void givenRoleListsOperation_whenChecked_thenAllowed() {
    assertThat(
            policy.isAllowed(
                "getApplications", ServiceName.CIVIL_MANAGE, Set.of(SecurityHelper.ACCESS_AS_USER)))
        .isTrue();
  }

  @Test
  void givenRoleDoesNotListOperation_whenChecked_thenDenied() {
    assertThat(
            policy.isAllowed(
                "getApplications",
                ServiceName.CIVIL_MANAGE,
                Set.of(SecurityHelper.ACCESS_AS_PROVIDER)))
        .isFalse();
  }

  @Test
  void givenOperationBelongsToAnotherApp_whenChecked_thenDenied() {
    assertThat(
            policy.isAllowed(
                "makeDecision", ServiceName.CIVIL_MANAGE, Set.of(SecurityHelper.ACCESS_AS_USER)))
        .isFalse();
  }

  @Test
  void givenAnyScopeGrantsOperation_whenChecked_thenAllowed() {
    assertThat(
            policy.isAllowed(
                "getApplications",
                ServiceName.CIVIL_MANAGE,
                Set.of(SecurityHelper.ACCESS_AS_PROVIDER, SecurityHelper.ACCESS_AS_USER)))
        .isTrue();
  }

  @Test
  void givenUnrecognisedScopeOnly_whenChecked_thenDenied() {
    assertThat(policy.isAllowed("getApplications", ServiceName.CIVIL_MANAGE, Set.of("other")))
        .isFalse();
  }

  @Test
  void givenUnrestrictedOperation_whenChecked_thenAllowedForAnyCaller() {
    assertThat(policy.isAllowed("getSdsHealth", ServiceName.CIVIL_APPLY, Set.of())).isTrue();
  }

  @Test
  void givenNoOperationsForRole_whenChecked_thenDenied() {
    assertThat(
            policy.isAllowed(
                "linkApplication", ServiceName.CIVIL_APPLY, Set.of(SecurityHelper.ACCESS_AS_USER)))
        .isFalse();
  }

  @Test
  void givenAccessScope_whenChecked_thenHasRecognisedAccess() {
    assertThat(policy.hasRecognisedAccess(Set.of("other", SecurityHelper.ACCESS_AS_USER))).isTrue();
  }

  @Test
  void givenNoAccessScope_whenChecked_thenNoRecognisedAccess() {
    assertThat(policy.hasRecognisedAccess(Set.of("other"))).isFalse();
    assertThat(policy.hasRecognisedAccess(Set.of())).isFalse();
  }

  @Test
  void givenNoMappingConfigured_whenBuilt_thenDeniesEverything() {
    EndpointPermissionPolicy empty =
        new EndpointPermissionPolicy(new EndpointPermissionProperties(null, null, null, null));

    assertThat(
            empty.isAllowed(
                "getApplications", ServiceName.CIVIL_MANAGE, Set.of(SecurityHelper.ACCESS_AS_USER)))
        .isFalse();
  }
}
