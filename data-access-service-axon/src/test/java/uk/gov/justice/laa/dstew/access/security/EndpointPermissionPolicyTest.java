package uk.gov.justice.laa.dstew.access.security;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_PROVIDER;
import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_USER;

import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy.CallerClaims;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy.CallingApp;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionProperties.Caller;

class EndpointPermissionPolicyTest {

  private static final String AUTO_GRANT_ROLE = SecurityHelper.DECIDE_AUTO_GRANT_ROLE;
  private static final String UNKNOWN_CALLER = "could not be identified";
  private static final String NOT_PERMITTED = "not permitted";
  private static final CallingApp MANAGE = new CallingApp("CIVIL_MANAGE", ServiceName.CIVIL_MANAGE);
  private static final CallingApp DECIDE = new CallingApp("CIVIL_DECIDE", ServiceName.CIVIL_DECIDE);
  private static final CallingApp AUTO_GRANT =
      new CallingApp("DECIDE_AUTO_GRANT", ServiceName.CIVIL_DECIDE);

  private final EndpointPermissionProperties properties =
      new EndpointPermissionProperties(
          Set.of("getSdsHealth"),
          null,
          Map.of(
              "CIVIL_MANAGE",
              new Caller(
                  null,
                  Set.of("manage-client", "manage-client-2"),
                  null,
                  Set.of(ACCESS_AS_USER, ACCESS_AS_PROVIDER),
                  Set.of("getPriorAuthority"),
                  Map.of(ACCESS_AS_USER, Set.of("getApplications"))),
              "CIVIL_DECIDE",
              new Caller(
                  null,
                  Set.of("decide-client"),
                  null,
                  Set.of(ACCESS_AS_USER),
                  Set.of("makeDecision"),
                  null),
              "DECIDE_AUTO_GRANT",
              new Caller(
                  ServiceName.CIVIL_DECIDE,
                  Set.of("auto-grant-client"),
                  Set.of(AUTO_GRANT_ROLE),
                  null,
                  Set.of("getApplicationById"),
                  null)));
  private final EndpointPermissionPolicy policy = new EndpointPermissionPolicy(properties);

  @Test
  void givenConfiguredClientId_whenValidated_thenReturnsCaller() {
    assertThat(policy.validateCall("getPriorAuthority", user("manage-client-2", ACCESS_AS_USER)))
        .isEqualTo(MANAGE);
  }

  @Test
  void givenCallerWithServiceName_whenValidated_thenUsesThatServiceName() {
    assertThat(
            policy.validateCall(
                "getApplicationById", appOnly("auto-grant-client", AUTO_GRANT_ROLE)))
        .isEqualTo(AUTO_GRANT);
  }

  @Test
  void givenCallerWithoutServiceName_whenBuilt_thenServiceNameDefaultsToCallerName() {
    assertThat(properties.callers().get("CIVIL_MANAGE").serviceName())
        .isEqualTo(ServiceName.CIVIL_MANAGE);
  }

  @Test
  void givenCallerNameIsNotServiceName_whenBuiltWithoutServiceName_thenFails() {
    Map<String, Caller> callers =
        Map.of("DECIDE_BATCH", new Caller(null, Set.of("batch-client"), null, null, null, null));

    assertThatThrownBy(() -> new EndpointPermissionProperties(null, null, callers))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("DECIDE_BATCH");
  }

  @Test
  void givenUnknownBlankOrMissingClientId_whenValidated_thenDenied() {
    assertDenied("getPriorAuthority", user("other", ACCESS_AS_USER), UNKNOWN_CALLER);
    assertDenied("getPriorAuthority", user(" ", ACCESS_AS_USER), UNKNOWN_CALLER);
    assertDenied("getPriorAuthority", user(null, ACCESS_AS_USER), UNKNOWN_CALLER);
  }

  @Test
  void givenNoClaimConfigured_whenRead_thenDefaultsToAzp() {
    assertThat(policy.clientIdClaim()).isEqualTo("azp");
  }

  @Test
  void givenCallerListsOperation_whenValidatedWithAnyOfItsScopes_thenAllowed() {
    assertThat(policy.validateCall("getPriorAuthority", user("manage-client", ACCESS_AS_USER)))
        .isEqualTo(MANAGE);
    assertThat(policy.validateCall("getPriorAuthority", user("manage-client", ACCESS_AS_PROVIDER)))
        .isEqualTo(MANAGE);
  }

  @Test
  void givenScopeOperation_whenValidatedWithThatScope_thenAllowed() {
    assertThat(policy.validateCall("getApplications", user("manage-client", ACCESS_AS_USER)))
        .isEqualTo(MANAGE);
  }

  @Test
  void givenScopeOperation_whenValidatedWithAnotherScope_thenDenied() {
    assertDenied("getApplications", user("manage-client", ACCESS_AS_PROVIDER), NOT_PERMITTED);
  }

  @Test
  void givenScopeTheCallerMayNotUse_whenValidated_thenDenied() {
    assertDenied("makeDecision", user("decide-client", ACCESS_AS_PROVIDER), NOT_PERMITTED);
  }

  @Test
  void givenOperationBelongsToAnotherCaller_whenValidated_thenDenied() {
    assertDenied("makeDecision", user("manage-client", ACCESS_AS_USER), NOT_PERMITTED);
  }

  @Test
  void givenAnyScopeGrantsOperation_whenValidated_thenAllowed() {
    assertThat(
            policy.validateCall(
                "getApplications", user("manage-client", ACCESS_AS_PROVIDER, ACCESS_AS_USER)))
        .isEqualTo(MANAGE);
  }

  @Test
  void givenUnrecognisedScopeOnly_whenValidated_thenDenied() {
    assertDenied("getPriorAuthority", user("manage-client", "other"), NOT_PERMITTED);
  }

  @Test
  void givenUnrestrictedOperation_whenCallerIdentified_thenAllowedWithoutScopeOrOperation() {
    assertThat(policy.validateCall("getSdsHealth", user("decide-client"))).isEqualTo(DECIDE);
  }

  @Test
  void givenUnrestrictedOperation_whenCallerUnknown_thenDenied() {
    assertDenied("getSdsHealth", user("other"), UNKNOWN_CALLER);
  }

  @Test
  void givenAppOnlyCaller_whenOperationNotListed_thenDenied() {
    assertDenied(
        "recordAutoGrantOutcome", appOnly("auto-grant-client", AUTO_GRANT_ROLE), NOT_PERMITTED);
  }

  @Test
  void givenAppOnlyCallerWithoutAppRole_whenValidated_thenDenied() {
    assertDenied("getApplicationById", appOnly("auto-grant-client", "OTHER_ROLE"), UNKNOWN_CALLER);
  }

  @Test
  void givenAppOnlyCallerClientId_whenTokenHasScope_thenDenied() {
    CallerClaims delegated =
        new CallerClaims("auto-grant-client", Set.of(ACCESS_AS_USER), Set.of(AUTO_GRANT_ROLE));

    assertDenied("getApplicationById", delegated, NOT_PERMITTED);
  }

  @Test
  void givenUserCallerClientId_whenTokenHasNoScope_thenDenied() {
    assertDenied("getPriorAuthority", appOnly("manage-client"), NOT_PERMITTED);
  }

  @Test
  void givenAbsentClaims_whenBuilt_thenDefaultsToEmpty() {
    CallerClaims claims = new CallerClaims("client", null, null);

    assertThat(claims.scopes()).isEmpty();
    assertThat(claims.appRoles()).isEmpty();
  }

  @Test
  void givenNoMappingConfigured_whenBuilt_thenDeniesEverything() {
    EndpointPermissionPolicy empty =
        new EndpointPermissionPolicy(new EndpointPermissionProperties(null, null, null));

    assertThatThrownBy(
            () -> empty.validateCall("getApplications", user("manage-client", ACCESS_AS_USER)))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining(UNKNOWN_CALLER);
  }

  private void assertDenied(String operationId, CallerClaims claims, String reason) {
    assertThatThrownBy(() -> policy.validateCall(operationId, claims))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining(reason);
  }

  private static CallerClaims user(String clientId, String... scopes) {
    return new CallerClaims(clientId, Set.of(scopes), Set.of());
  }

  private static CallerClaims appOnly(String clientId, String... appRoles) {
    return new CallerClaims(clientId, Set.of(), Set.of(appRoles));
  }
}
