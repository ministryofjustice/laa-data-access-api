package uk.gov.justice.laa.dstew.access.security;

import static org.assertj.core.api.Assertions.assertThat;

import io.swagger.v3.oas.annotations.Operation;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.AnnotatedBeanDefinition;
import org.springframework.boot.context.properties.bind.Binder;
import org.springframework.boot.context.properties.source.ConfigurationPropertySources;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.context.annotation.ClassPathScanningCandidateComponentProvider;
import org.springframework.core.env.MutablePropertySources;
import org.springframework.core.env.PropertySource;
import org.springframework.core.io.ClassPathResource;
import uk.gov.justice.laa.dstew.access.model.ServiceName;

/** Checks the shipped caller-to-operations mapping against application.yml and the API spec. */
class EndpointPermissionMappingTest {

  /** In the spec but granted to nobody in the Scope Roles sheet. */
  private static final Set<String> SPEC_OPERATIONS_GRANTED_TO_NOBODY = Set.of("updateApplication");

  /** In the Scope Roles sheet but with no endpoint in the spec yet. */
  private static final Set<String> SHEET_OPERATIONS_WITH_NO_ENDPOINT =
      Set.of("getIndividuals", "getLinkCandidates");

  private static EndpointPermissionProperties mapping;

  @BeforeAll
  static void loadMapping() throws IOException {
    List<PropertySource<?>> sources =
        new YamlPropertySourceLoader()
            .load("application", new ClassPathResource("application.yml"));
    MutablePropertySources propertySources = new MutablePropertySources();
    sources.forEach(propertySources::addLast);
    mapping =
        new Binder(ConfigurationPropertySources.from(propertySources))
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
