package uk.gov.justice.laa.dstew.access.security;

import java.util.Map;
import java.util.Set;
import uk.gov.justice.laa.dstew.access.model.ServiceName;

/**
 * Decides whether a caller may call an endpoint, using a mapping of role to operation ids.
 *
 * <p>The caller's role is the calling application plus the access type, for example {@code CM_AAU}
 * for Civil Manage using {@code access_as_user}. The calling application comes from {@code
 * X-Service-Name}, which the caller sets itself. It is not yet bound to the token, so this policy
 * is not safe to rely on until it is.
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
