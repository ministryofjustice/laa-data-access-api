package uk.gov.justice.laa.dstew.access.security;

import java.util.Optional;
import java.util.Set;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionProperties.Caller;

/**
 * Decides whether a caller may call an endpoint, using each calling application's allowed scopes
 * and operation ids.
 *
 * <p>The calling application is resolved from the client id in the validated token, never from a
 * header the caller sets.
 */
public class EndpointPermissionPolicy {

  private static final Set<String> ACCESS_SCOPES =
      Set.of(SecurityHelper.ACCESS_AS_USER, SecurityHelper.ACCESS_AS_PROVIDER);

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

  /** The calling application whose configured client ids include the given one, if any. */
  public Optional<CallingApp> callingApp(String clientId) {
    if (clientId == null || clientId.isBlank()) {
      return Optional.empty();
    }
    return properties.callers().entrySet().stream()
        .filter(entry -> entry.getValue().clientIds().contains(clientId))
        .map(entry -> new CallingApp(entry.getKey(), entry.getValue().serviceName()))
        .findFirst();
  }

  /** The token claim that holds the calling application's client id. */
  public String clientIdClaim() {
    return properties.clientIdClaim();
  }

  /**
   * Whether the token carries an access scope this mapping understands. A token without one, such
   * as an application-only token, is left to the existing URI and role rules.
   */
  public boolean hasRecognisedAccess(Set<String> scopes) {
    return scopes.stream().anyMatch(ACCESS_SCOPES::contains);
  }

  /**
   * Whether the calling application may call the operation with any of the token's scopes. A scope
   * counts only if the caller may use it, and then grants the caller's operations plus any extra
   * operations listed for that scope.
   */
  public boolean isAllowed(String operationId, CallingApp callingApp, Set<String> scopes) {
    if (properties.unrestrictedOperations().contains(operationId)) {
      return true;
    }
    Caller caller = properties.callers().get(callingApp.name());
    if (caller == null) {
      return false;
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
