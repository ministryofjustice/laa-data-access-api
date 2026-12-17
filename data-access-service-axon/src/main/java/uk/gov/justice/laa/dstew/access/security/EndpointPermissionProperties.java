package uk.gov.justice.laa.dstew.access.security;

import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import uk.gov.justice.laa.dstew.access.model.ServiceName;

/**
 * Lists each calling application and the OpenAPI operation ids it may call.
 *
 * @param unrestrictedOperations operation ids any caller may call, for example health checks
 * @param clientIdClaim token claim holding the calling application's client id, {@code azp} by
 *     default
 * @param callers calling application name to what it may do
 */
@ConfigurationProperties(prefix = "endpoint-permissions")
public record EndpointPermissionProperties(
    Set<String> unrestrictedOperations, String clientIdClaim, Map<String, Caller> callers) {

  /** Defaults absent values to empty so an unconfigured mapping denies everything. */
  public EndpointPermissionProperties {
    unrestrictedOperations =
        unrestrictedOperations == null ? Set.of() : Set.copyOf(unrestrictedOperations);
    clientIdClaim = clientIdClaim == null || clientIdClaim.isBlank() ? "azp" : clientIdClaim;
    callers = callers == null ? Map.of() : withServiceNames(callers);
  }

  private static Map<String, Caller> withServiceNames(Map<String, Caller> callers) {
    Map<String, Caller> resolved = new HashMap<>();
    callers.forEach((name, caller) -> resolved.put(name, caller.withServiceNameOrDefault(name)));
    return Map.copyOf(resolved);
  }

  /**
   * What one calling application may do.
   *
   * @param serviceName the {@code X-Service-Name} this caller sends; defaults to the caller's name
   * @param clientIds client ids the caller signs in with, matched against the token claim
   * @param appRoles Entra app roles the token must hold, all of them, for this caller to match
   * @param scopes access scopes the caller may use; none means the caller uses app-only tokens
   *     without scopes
   * @param operations operation ids the caller may call with any of its scopes
   * @param scopeOperations extra operation ids the caller may call only with a given scope
   */
  public record Caller(
      ServiceName serviceName,
      Set<String> clientIds,
      Set<String> appRoles,
      Set<String> scopes,
      Set<String> operations,
      Map<String, Set<String>> scopeOperations) {

    /** Defaults absent values to empty. */
    public Caller {
      clientIds = clientIds == null ? Set.of() : Set.copyOf(clientIds);
      appRoles = appRoles == null ? Set.of() : Set.copyOf(appRoles);
      scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
      operations = operations == null ? Set.of() : Set.copyOf(operations);
      scopeOperations = scopeOperations == null ? Map.of() : Map.copyOf(scopeOperations);
    }

    private Caller withServiceNameOrDefault(String callerName) {
      if (serviceName != null) {
        return this;
      }
      try {
        return new Caller(
            ServiceName.fromValue(callerName),
            clientIds,
            appRoles,
            scopes,
            operations,
            scopeOperations);
      } catch (IllegalArgumentException exception) {
        throw new IllegalStateException(
            "Caller " + callerName + " is not a service name, so it must set service-name",
            exception);
      }
    }
  }
}
