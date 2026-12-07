package uk.gov.justice.laa.dstew.access.security;

import java.util.Map;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Maps each caller role to the OpenAPI operation ids it may call.
 *
 * <p>A role is the calling application code plus the access type, for example {@code CM_AAU} (Civil
 * Manage, {@code access_as_user}). See {@link EndpointPermissionPolicy} for the codes.
 *
 * @param roles role name to the operation ids that role may call
 * @param unrestrictedOperations operation ids any caller may call, for example health checks
 */
@ConfigurationProperties(prefix = "endpoint-permissions")
public record EndpointPermissionProperties(
    Map<String, Set<String>> roles, Set<String> unrestrictedOperations) {

  /** Defaults absent values to empty so an unconfigured mapping denies everything. */
  public EndpointPermissionProperties {
    roles = roles == null ? Map.of() : Map.copyOf(roles);
    unrestrictedOperations =
        unrestrictedOperations == null ? Set.of() : Set.copyOf(unrestrictedOperations);
  }
}
