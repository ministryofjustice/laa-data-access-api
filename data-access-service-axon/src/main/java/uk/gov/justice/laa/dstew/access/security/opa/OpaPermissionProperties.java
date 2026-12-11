package uk.gov.justice.laa.dstew.access.security.opa;

import java.net.URI;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import org.springframework.boot.context.properties.ConfigurationProperties;
import uk.gov.justice.laa.dstew.access.model.ServiceName;

/**
 * Settings for the OPA-backed endpoint permission check.
 *
 * @param clientIdClaim token claim holding the calling application's client id, {@code azp} by
 *     default
 * @param clientIds calling application to the client ids it signs in with
 * @param opa where to reach the OPA sidecar
 */
@ConfigurationProperties(prefix = "endpoint-permissions")
public record OpaPermissionProperties(
    String clientIdClaim, Map<ServiceName, Set<String>> clientIds, Opa opa) {

  /**
   * Where to reach OPA.
   *
   * @param baseUrl base URL of the sidecar
   * @param timeout connect and read timeout
   */
  public record Opa(URI baseUrl, Duration timeout) {
    /** Defaults to a sidecar on localhost with a short timeout. */
    public Opa {
      baseUrl = baseUrl == null ? URI.create("http://localhost:8181") : baseUrl;
      timeout = timeout == null ? Duration.ofSeconds(2) : timeout;
    }
  }

  /** Defaults absent values so an unconfigured mapping identifies no caller. */
  public OpaPermissionProperties {
    clientIdClaim = clientIdClaim == null || clientIdClaim.isBlank() ? "azp" : clientIdClaim;
    clientIds = clientIds == null ? Map.of() : Map.copyOf(clientIds);
    opa = opa == null ? new Opa(null, null) : opa;
  }

  /** The calling application whose configured client ids include the given one, if any. */
  public Optional<ServiceName> callingApp(String clientId) {
    if (clientId == null || clientId.isBlank()) {
      return Optional.empty();
    }
    return clientIds.entrySet().stream()
        .filter(entry -> entry.getValue().contains(clientId))
        .map(Map.Entry::getKey)
        .findFirst();
  }
}
