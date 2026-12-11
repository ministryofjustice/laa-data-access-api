package uk.gov.justice.laa.dstew.access.config.interceptor;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import org.jspecify.annotations.NonNull;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import uk.gov.justice.laa.dstew.access.config.ServiceNameContext;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;
import uk.gov.justice.laa.dstew.access.security.opa.OpaAuthorizationClient;
import uk.gov.justice.laa.dstew.access.security.opa.OpaAuthorizationInput;
import uk.gov.justice.laa.dstew.access.security.opa.OpaPermissionProperties;

/**
 * Rejects a request when OPA does not allow the calling application to call the endpoint.
 *
 * <p>The endpoint is identified by its OpenAPI {@code operationId}, read from the generated API
 * interface. The calling application is resolved from the token's client id. This class decides who
 * is calling and what is being called; the rules about what that caller may do live in OPA.
 */
public class OpaEndpointPermissionInterceptor implements HandlerInterceptor {

  private static final Set<String> ACCESS_SCOPES =
      Set.of(SecurityHelper.ACCESS_AS_USER, SecurityHelper.ACCESS_AS_PROVIDER);

  private final OpaPermissionProperties properties;
  private final OpaAuthorizationClient opaClient;
  private final ServiceNameContext serviceNameContext;

  /**
   * Creates the interceptor.
   *
   * @param properties calling-application mapping and claim name
   * @param opaClient client used to ask OPA for the decision
   * @param serviceNameContext holder for the validated {@code X-Service-Name} header
   */
  public OpaEndpointPermissionInterceptor(
      OpaPermissionProperties properties,
      OpaAuthorizationClient opaClient,
      ServiceNameContext serviceNameContext) {
    this.properties = properties;
    this.opaClient = opaClient;
    this.serviceNameContext = serviceNameContext;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) {
    if (!(handler instanceof HandlerMethod handlerMethod)) {
      return true;
    }
    Set<String> scopes = SecurityHelper.getScopes();
    if (scopes.stream().noneMatch(ACCESS_SCOPES::contains)) {
      return true;
    }
    String operationId =
        operationId(handlerMethod)
            .orElseThrow(() -> new AccessDeniedException("Endpoint has no operation id"));
    ServiceName callingApp =
        SecurityHelper.getClaimAsString(properties.clientIdClaim())
            .flatMap(properties::callingApp)
            .orElseThrow(
                () ->
                    new AccessDeniedException(
                        "The calling application could not be identified from the token"));
    ServiceName declaredApp = serviceNameContext.getServiceName();
    if (declaredApp != null && declaredApp != callingApp) {
      throw new AccessDeniedException("X-Service-Name does not match the calling application");
    }
    boolean allowed =
        opaClient.isAllowed(
            new OpaAuthorizationInput(
                operationId,
                callingApp.name(),
                new TreeSet<>(scopes),
                SecurityHelper.getLaaAccounts()));
    if (!allowed) {
      throw new AccessDeniedException("Caller is not permitted to call " + operationId);
    }
    return true;
  }

  private Optional<String> operationId(HandlerMethod handlerMethod) {
    return Optional.ofNullable(
            AnnotatedElementUtils.findMergedAnnotation(handlerMethod.getMethod(), Operation.class))
        .map(Operation::operationId)
        .filter(operationId -> !operationId.isBlank());
  }
}
