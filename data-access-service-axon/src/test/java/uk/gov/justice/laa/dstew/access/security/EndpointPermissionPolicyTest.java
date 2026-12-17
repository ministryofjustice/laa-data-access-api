package uk.gov.justice.laa.dstew.access.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_PROVIDER;
import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_USER;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy.CallingApp;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionProperties.Caller;

class EndpointPermissionPolicyTest {

  private static final CallingApp MANAGE = new CallingApp("CIVIL_MANAGE", ServiceName.CIVIL_MANAGE);
  private static final CallingApp DECIDE = new CallingApp("CIVIL_DECIDE", ServiceName.CIVIL_DECIDE);
  private static final CallingApp DECIDE_BATCH =
      new CallingApp("DECIDE_BATCH", ServiceName.CIVIL_DECIDE);

  private final EndpointPermissionProperties properties =
      new EndpointPermissionProperties(
          Set.of("getSdsHealth"),
          null,
          Map.of(
              "CIVIL_MANAGE",
              new Caller(
                  null,
                  Set.of("manage-client", "manage-client-2"),
                  Set.of(ACCESS_AS_USER, ACCESS_AS_PROVIDER),
                  Set.of("getPriorAuthority"),
                  Map.of(ACCESS_AS_USER, Set.of("getApplications"))),
              "CIVIL_DECIDE",
              new Caller(
                  null,
                  Set.of("decide-client"),
                  Set.of(ACCESS_AS_USER),
                  Set.of("makeDecision"),
                  null),
              "DECIDE_BATCH",
              new Caller(
                  ServiceName.CIVIL_DECIDE,
                  Set.of("batch-client"),
                  Set.of(ACCESS_AS_USER),
                  null,
                  null)));
  private final EndpointPermissionPolicy policy = new EndpointPermissionPolicy(properties);

  @Test
  void givenConfiguredClientId_whenResolved_thenReturnsCaller() {
    assertThat(policy.callingApp("manage-client-2")).contains(MANAGE);
  }

  @Test
  void givenCallerWithServiceName_whenResolved_thenUsesThatServiceName() {
    assertThat(policy.callingApp("batch-client")).contains(DECIDE_BATCH);
  }

  @Test
  void givenCallerWithoutServiceName_whenBuilt_thenServiceNameDefaultsToCallerName() {
    assertThat(properties.callers().get("CIVIL_MANAGE").serviceName())
        .isEqualTo(ServiceName.CIVIL_MANAGE);
  }

  @Test
  void givenCallerNameIsNotServiceName_whenBuiltWithoutServiceName_thenFails() {
    Map<String, Caller> callers =
        Map.of("DECIDE_BATCH", new Caller(null, Set.of("batch-client"), null, null, null));

    assertThatThrownBy(() -> new EndpointPermissionProperties(null, null, callers))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("DECIDE_BATCH");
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
  void givenCallerListsOperation_whenCheckedWithAnyOfItsScopes_thenAllowed() {
    assertThat(policy.isAllowed("getPriorAuthority", MANAGE, Set.of(ACCESS_AS_USER))).isTrue();
    assertThat(policy.isAllowed("getPriorAuthority", MANAGE, Set.of(ACCESS_AS_PROVIDER))).isTrue();
  }

  @Test
  void givenScopeOperation_whenCheckedWithThatScope_thenAllowed() {
    assertThat(policy.isAllowed("getApplications", MANAGE, Set.of(ACCESS_AS_USER))).isTrue();
  }

  @Test
  void givenScopeOperation_whenCheckedWithAnotherScope_thenDenied() {
    assertThat(policy.isAllowed("getApplications", MANAGE, Set.of(ACCESS_AS_PROVIDER))).isFalse();
  }

  @Test
  void givenScopeTheCallerMayNotUse_whenChecked_thenDenied() {
    assertThat(policy.isAllowed("makeDecision", DECIDE, Set.of(ACCESS_AS_PROVIDER))).isFalse();
  }

  @Test
  void givenOperationBelongsToAnotherCaller_whenChecked_thenDenied() {
    assertThat(policy.isAllowed("makeDecision", MANAGE, Set.of(ACCESS_AS_USER))).isFalse();
  }

  @Test
  void givenAnyScopeGrantsOperation_whenChecked_thenAllowed() {
    assertThat(
            policy.isAllowed("getApplications", MANAGE, Set.of(ACCESS_AS_PROVIDER, ACCESS_AS_USER)))
        .isTrue();
  }

  @Test
  void givenUnrecognisedScopeOnly_whenChecked_thenDenied() {
    assertThat(policy.isAllowed("getPriorAuthority", MANAGE, Set.of("other"))).isFalse();
  }

  @Test
  void givenUnrestrictedOperation_whenChecked_thenAllowedForAnyCaller() {
    assertThat(
            policy.isAllowed(
                "getSdsHealth", new CallingApp("unknown", ServiceName.CIVIL_APPLY), Set.of()))
        .isTrue();
  }

  @Test
  void givenNoOperationsForCaller_whenChecked_thenDenied() {
    assertThat(policy.isAllowed("makeDecision", DECIDE_BATCH, Set.of(ACCESS_AS_USER))).isFalse();
  }

  @Test
  void givenUnknownCaller_whenChecked_thenDenied() {
    assertThat(
            policy.isAllowed(
                "getPriorAuthority",
                new CallingApp("CIVIL_APPLY", ServiceName.CIVIL_APPLY),
                Set.of(ACCESS_AS_USER)))
        .isFalse();
  }

  @Test
  void givenAccessScope_whenChecked_thenHasRecognisedAccess() {
    assertThat(policy.hasRecognisedAccess(Set.of("other", ACCESS_AS_USER))).isTrue();
  }

  @Test
  void givenNoAccessScope_whenChecked_thenNoRecognisedAccess() {
    assertThat(policy.hasRecognisedAccess(Set.of("other"))).isFalse();
    assertThat(policy.hasRecognisedAccess(Set.of())).isFalse();
  }

  @Test
  void givenNoMappingConfigured_whenBuilt_thenDeniesEverything() {
    EndpointPermissionPolicy empty =
        new EndpointPermissionPolicy(new EndpointPermissionProperties(null, null, null));

    assertThat(empty.callingApp("manage-client")).isEmpty();
    assertThat(empty.isAllowed("getApplications", MANAGE, Set.of(ACCESS_AS_USER))).isFalse();
  }
}
