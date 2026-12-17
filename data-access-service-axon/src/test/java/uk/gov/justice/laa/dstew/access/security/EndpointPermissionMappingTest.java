package uk.gov.justice.laa.dstew.access.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.annotations.Operation;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.bind.PropertySourcesPlaceholdersResolver;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.env.MapPropertySource;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import org.springframework.security.access.AccessDeniedException;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy.CallerClaims;

/** Checks the shipped caller-to-operations mapping against application.yml and the API spec. */
class EndpointPermissionMappingTest {

  /** In the spec but granted to nobody in the Scope Roles sheet. */
  private static final Set<String> SPEC_OPERATIONS_GRANTED_TO_NOBODY = Set.of("updateApplication");

  /** In the Scope Roles sheet but with no endpoint in the spec yet. */
  private static final Set<String> SHEET_OPERATIONS_WITH_NO_ENDPOINT =
      Set.of("getIndividuals", "getLinkCandidates");

  private static final Map<String, Object> CLIENT_IDS =
      Map.of(
          "CIVIL_APPLY_CLIENT_ID", "apply-client",
          "CIVIL_DECIDE_CLIENT_ID", "decide-client",
          "CIVIL_MANAGE_CLIENT_ID", "manage-client",
          "DECIDE_AUTO_GRANT_CLIENT_ID", "auto-grant-client");

  private static final List<Set<String>> TOKEN_SCOPES =
      List.of(
          Set.of(),
          Set.of(SecurityHelper.ACCESS_AS_USER),
          Set.of(SecurityHelper.ACCESS_AS_PROVIDER),
          Set.of(SecurityHelper.ACCESS_AS_USER, SecurityHelper.ACCESS_AS_PROVIDER),
          Set.of("unknown_scope"));

  private static final List<Set<String>> TOKEN_APP_ROLES =
      List.of(Set.of(), Set.of(SecurityHelper.DECIDE_AUTO_GRANT_ROLE));

  private static EndpointPermissionProperties mapping;

  @BeforeAll
  static void loadMapping() throws IOException {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yml"));
    MutablePropertySources propertySources = new MutablePropertySources();
    propertySources.addFirst(new MapPropertySource("clientIds", CLIENT_IDS));
    sources.forEach(propertySources::addLast);
    mapping =
        new Binder(
                ConfigurationPropertySources.from(propertySources),
                new PropertySourcesPlaceholdersResolver(propertySources))
            .bind("endpoint-permissions", EndpointPermissionProperties.class)
            .get();
  }

  @Test
  void givenShippedMapping_whenLoaded_thenEachAppHasItsSheetOperationsForBothScopes() {
    assertThat(mapping.callers())
        .containsOnlyKeys("CIVIL_APPLY", "CIVIL_DECIDE", "CIVIL_MANAGE", "DECIDE_AUTO_GRANT");
    assertThat(mapping.callers().get("CIVIL_APPLY").operations()).hasSize(8);
    assertThat(mapping.callers().get("CIVIL_DECIDE").operations()).hasSize(20);
    assertThat(mapping.callers().get("CIVIL_MANAGE").operations()).hasSize(10);
    for (String name : List.of("CIVIL_APPLY", "CIVIL_DECIDE", "CIVIL_MANAGE")) {
      EndpointPermissionProperties.Caller caller = mapping.callers().get(name);
      assertThat(caller.serviceName()).isEqualTo(ServiceName.fromValue(name));
      assertThat(caller.appRoles()).isEmpty();
      assertThat(caller.scopes())
          .containsExactlyInAnyOrder(
              SecurityHelper.ACCESS_AS_USER, SecurityHelper.ACCESS_AS_PROVIDER);
      assertThat(caller.scopeOperations()).isEmpty();
    }
  }

  @Test
  void givenShippedMapping_whenLoaded_thenAutoGrantIsAppOnlyWithTodaysOperations() {
    EndpointPermissionProperties.Caller autoGrant = mapping.callers().get("DECIDE_AUTO_GRANT");

    assertThat(autoGrant.serviceName()).isEqualTo(ServiceName.CIVIL_DECIDE);
    assertThat(autoGrant.appRoles()).containsExactly(SecurityHelper.DECIDE_AUTO_GRANT_ROLE);
    assertThat(autoGrant.scopes()).isEmpty();
    assertThat(autoGrant.operations())
        .containsExactlyInAnyOrder("getApplicationById", "recordAutoGrantOutcome");
  }

  @Test
  void givenShippedMapping_whenLoaded_thenEveryAppHasClientIds() {
    mapping.callers().values().forEach(caller -> assertThat(caller.clientIds()).isNotEmpty());
    assertThat(mapping.clientIdClaim()).isEqualTo("azp");
  }

  @ParameterizedTest
  @ValueSource(strings = {"CIVIL_APPLY", "CIVIL_DECIDE", "CIVIL_MANAGE"})
  void givenUserApp_whenEveryOperationScopeAndRoleTried_thenOnlyItsScopesAndOperationsAllowed(
      String app) throws ClassNotFoundException {
    Set<String> operations = mapping.callers().get(app).operations();

    List<String> mismatches =
        mismatches(
            app,
            (operationId, scopes, appRoles) ->
                mapping.unrestrictedOperations().contains(operationId)
                    || (hasAccessScope(scopes) && operations.contains(operationId)));

    assertThat(mismatches).isEmpty();
  }

  @Test
  void givenAutoGrant_whenEveryOperationScopeAndRoleTried_thenOnlyAppOnlyTokenWithRoleAllowed()
      throws ClassNotFoundException {
    Set<String> operations = mapping.callers().get("DECIDE_AUTO_GRANT").operations();

    List<String> mismatches =
        mismatches(
            "DECIDE_AUTO_GRANT",
            (operationId, scopes, appRoles) ->
                appRoles.contains(SecurityHelper.DECIDE_AUTO_GRANT_ROLE)
                    && (mapping.unrestrictedOperations().contains(operationId)
                        || (scopes.isEmpty() && operations.contains(operationId))));

    assertThat(mismatches).isEmpty();
  }

  @Test
  void givenUnknownClient_whenEveryOperationScopeAndRoleTried_thenAllDenied()
      throws ClassNotFoundException {
    EndpointPermissionPolicy policy = new EndpointPermissionPolicy(mapping);
    List<String> allowed = new ArrayList<>();
    for (String operationId : allOperationIds()) {
      for (Set<String> scopes : TOKEN_SCOPES) {
        for (Set<String> appRoles : TOKEN_APP_ROLES) {
          if (isAllowed(policy, operationId, new CallerClaims("unknown", scopes, appRoles))) {
            allowed.add(operationId + " scopes=" + scopes + " roles=" + appRoles);
          }
        }
      }
    }

    assertThat(allowed).isEmpty();
  }

  @Test
  void givenShippedMapping_whenComparedToSpec_thenEveryEndpointIsGrantedOrKnownUngranted()
      throws ClassNotFoundException {
    Set<String> specOperations = specOperationIds();
    Set<String> granted = new TreeSet<>();
    mapping
        .callers()
        .values()
        .forEach(
            caller -> {
              granted.addAll(caller.operations());
              caller.scopeOperations().values().forEach(granted::addAll);
            });
    granted.addAll(mapping.unrestrictedOperations());

    Set<String> ungranted = new TreeSet<>(specOperations);
    ungranted.removeAll(granted);
    Set<String> grantedWithoutEndpoint = new TreeSet<>(granted);
    grantedWithoutEndpoint.removeAll(specOperations);

    assertThat(ungranted).containsExactlyInAnyOrderElementsOf(SPEC_OPERATIONS_GRANTED_TO_NOBODY);
    assertThat(grantedWithoutEndpoint)
        .containsExactlyInAnyOrderElementsOf(SHEET_OPERATIONS_WITH_NO_ENDPOINT);
  }

  private interface ExpectedRule {
    boolean allows(String operationId, Set<String> scopes, Set<String> appRoles);
  }

  /** Tries every operation, scope set and role set for the app's client id against the rule. */
  private static List<String> mismatches(String app, ExpectedRule expected)
      throws ClassNotFoundException {
    EndpointPermissionPolicy policy = new EndpointPermissionPolicy(mapping);
    String clientId = mapping.callers().get(app).clientIds().iterator().next();
    List<String> mismatches = new ArrayList<>();
    for (String operationId : allOperationIds()) {
      for (Set<String> scopes : TOKEN_SCOPES) {
        for (Set<String> appRoles : TOKEN_APP_ROLES) {
          boolean actual =
              isAllowed(policy, operationId, new CallerClaims(clientId, scopes, appRoles));
          if (actual != expected.allows(operationId, scopes, appRoles)) {
            mismatches.add(
                operationId + " scopes=" + scopes + " roles=" + appRoles + " allowed=" + actual);
          }
        }
      }
    }
    return mismatches;
  }

  private static boolean isAllowed(
      EndpointPermissionPolicy policy, String operationId, CallerClaims claims) {
    try {
      policy.validateCall(operationId, claims);
      return true;
    } catch (AccessDeniedException denied) {
      return false;
    }
  }

  private static boolean hasAccessScope(Set<String> scopes) {
    return scopes.contains(SecurityHelper.ACCESS_AS_USER)
        || scopes.contains(SecurityHelper.ACCESS_AS_PROVIDER);
  }

  /** Every operation in the spec plus every operation the mapping grants. */
  private static Set<String> allOperationIds() throws ClassNotFoundException {
    Set<String> operationIds = specOperationIds();
    mapping.callers().values().forEach(caller -> operationIds.addAll(caller.operations()));
    operationIds.addAll(mapping.unrestrictedOperations());
    return operationIds;
  }

  private static Set<String> specOperationIds() throws ClassNotFoundException {
    ClassPathScanningCandidateComponentProvider scanner =
        new ClassPathScanningCandidateComponentProvider(false) {
          @Override
          protected boolean isCandidateComponent(AnnotatedBeanDefinition beanDefinition) {
            return beanDefinition.getMetadata().isInterface();
          }
        };
    scanner.addIncludeFilter((reader, factory) -> true);
    Set<String> operationIds = new TreeSet<>();
    for (var definition : scanner.findCandidateComponents("uk.gov.justice.laa.dstew.access.api")) {
      for (var method : Class.forName(definition.getBeanClassName()).getMethods()) {
        Operation operation = method.getAnnotation(Operation.class);
        if (operation != null) {
          operationIds.add(operation.operationId());
        }
      }
    }
    return operationIds;
  }
}
