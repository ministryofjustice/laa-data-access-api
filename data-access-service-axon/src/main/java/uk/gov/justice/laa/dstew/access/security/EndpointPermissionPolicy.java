package uk.gov.justice.laa.dstew.access.security;

import java.util.Map;
import java.util.Optional;
import java.util.Set;
import uk.gov.justice.laa.dstew.access.model.ServiceName;

/**
 * Decides whether a caller may call an endpoint, using a mapping of role to operation ids.
 *
 * <p>The caller's role is the calling application plus the access type, for example {@code CM_AAU}
 * for Civil Manage using {@code access_as_user}. The calling application is resolved from the
 * client id in the validated token, never from a header the caller sets.
 */
public class EndpointPermissionPolicy {

  private static final Map<ServiceName, String> APP_CODES =
      Map.of(
          ServiceName.CIVIL_APPLY, "CA",
          ServiceName.CIVIL_DECIDE, "CD",
          ServiceName.CIVIL_MANAGE, "CM");

  private static final Map<String, String> ACCESS_CODES =
      Map.of(
          SecurityHelper.ACCESS_AS_USER, "AAU",
          SecurityHelper.ACCESS_AS_PROVIDER, "AAP");

  private final EndpointPermissionProperties properties;

  public EndpointPermissionPolicy(EndpointPermissionProperties properties) {
    this.properties = properties;
  }

  /** The calling application whose configured client ids include the given one, if any. */
  public Optional<ServiceName> callingApp(String clientId) {
    if (clientId == null || clientId.isBlank()) {
      return Optional.empty();
    }
    return properties.clientIds().entrySet().stream()
        .filter(entry -> entry.getValue().contains(clientId))
        .map(Map.Entry::getKey)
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
    return scopes.stream().anyMatch(ACCESS_CODES::containsKey);
  }

  /** Whether the calling application may call the operation with any of the token's scopes. */
  public boolean isAllowed(String operationId, ServiceName callingApp, Set<String> scopes) {
    if (properties.unrestrictedOperations().contains(operationId)) {
      return true;
    }
    String appCode = APP_CODES.get(callingApp);
    return scopes.stream()
        .map(ACCESS_CODES::get)
        .filter(accessCode -> accessCode != null)
        .map(accessCode -> appCode + "_" + accessCode)
        .anyMatch(role -> properties.roles().getOrDefault(role, Set.of()).contains(operationId));
  }
}
