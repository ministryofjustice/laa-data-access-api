package uk.gov.justice.laa.dstew.access.security;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.security.access.AccessDeniedException;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionProperties.Caller;

/**
 * Decides whether a caller may call an endpoint, using each calling application's client ids, app
 * roles, allowed scopes and operation ids. Anything not allowed by the configuration is denied.
 *
 * <p>The calling application is resolved from the client id in the validated token, never from a
 * header the caller sets.
 */
public class EndpointPermissionPolicy {

  private final EndpointPermissionProperties properties;

  public EndpointPermissionPolicy(EndpointPermissionProperties properties) {
    this.properties = properties;
  }

  /**
   * A calling application resolved from the token.
   *
   * @param name the caller's name in the configuration
   * @param serviceName the {@code X-Service-Name} the caller sends
   */
  public record CallingApp(String name, ServiceName serviceName) {}

  /**
   * The token claims used to identify the caller and check what it may call.
   *
   * @param clientId the calling application's client id
   * @param scopes the token's delegated scopes, empty for an app-only token
   * @param appRoles the token's Entra app roles
   */
  public record CallerClaims(String clientId, Set<String> scopes, Set<String> appRoles) {

    /** Defaults absent values to empty. */
    public CallerClaims {
      scopes = scopes == null ? Set.of() : Set.copyOf(scopes);
      appRoles = appRoles == null ? Set.of() : Set.copyOf(appRoles);
    }
  }

  /** The token claim that holds the calling application's client id. */
  public String clientIdClaim() {
    return properties.clientIdClaim();
  }

  /**
   * Checks the call and returns the calling application. Rejects an unknown client, a missing app
   * role, a scope the caller may not use, or an operation the caller is not allowed.
   *
   * @throws AccessDeniedException when the call is not allowed
   */
  public CallingApp validateCall(String operationId, CallerClaims claims) {
    Map.Entry<String, Caller> caller =
        findCaller(claims)
            .orElseThrow(
                () ->
                    new AccessDeniedException(
                        "The calling application could not be identified from the token"));
    if (!properties.unrestrictedOperations().contains(operationId)
        && !grants(caller.getValue(), operationId, claims.scopes())) {
      throw new AccessDeniedException("Caller is not permitted to call " + operationId);
    }
    return new CallingApp(caller.getKey(), caller.getValue().serviceName());
  }

  private Optional<Map.Entry<String, Caller>> findCaller(CallerClaims claims) {
    if (claims.clientId() == null || claims.clientId().isBlank()) {
      return Optional.empty();
    }
    return properties.callers().entrySet().stream()
        .filter(entry -> entry.getValue().clientIds().contains(claims.clientId()))
        .filter(entry -> claims.appRoles().containsAll(entry.getValue().appRoles()))
        .findFirst();
  }

  private static boolean grants(Caller caller, String operationId, Set<String> scopes) {
    if (caller.scopes().isEmpty()) {
      return scopes.isEmpty() && caller.operations().contains(operationId);
    }
    return scopes.stream()
        .filter(caller.scopes()::contains)
        .anyMatch(
            scope ->
                caller.operations().contains(operationId)
                    || caller
                        .scopeOperations()
                        .getOrDefault(scope, Set.of())
                        .contains(operationId));
  }
}
