package uk.gov.justice.laa.dstew.access.config.interceptor;

import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import java.util.Set;
import org.jspecify.annotations.NonNull;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerInterceptor;
import uk.gov.justice.laa.dstew.access.config.ServiceNameContext;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy.CallingApp;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;

/**
 * Rejects a request when the calling application is not allowed to call the endpoint.
 *
 * <p>The endpoint is identified by its OpenAPI {@code operationId}, read from the generated API
 * interface, so no per-endpoint annotation is needed. The calling application is resolved from the
 * token's client id. A {@code X-Service-Name} header that names a different application is
 * rejected.
 */
public class EndpointPermissionInterceptor implements HandlerInterceptor {

  private final EndpointPermissionPolicy policy;
  private final ServiceNameContext serviceNameContext;

  public EndpointPermissionInterceptor(
      EndpointPermissionPolicy policy, ServiceNameContext serviceNameContext) {
    this.policy = policy;
    this.serviceNameContext = serviceNameContext;
  }

  @Override
  public boolean preHandle(
      HttpServletRequest request, @NonNull HttpServletResponse response, @NonNull Object handler) {
    if (!(handler instanceof HandlerMethod handlerMethod)) {
      return true;
    }
    Set<String> scopes = SecurityHelper.getScopes();
    if (!policy.hasRecognisedAccess(scopes)) {
      return true;
    }
    String operationId =
        operationId(handlerMethod)
            .orElseThrow(() -> new AccessDeniedException("Endpoint has no operation id"));
    CallingApp callingApp =
        SecurityHelper.getClaimAsString(policy.clientIdClaim())
            .flatMap(policy::callingApp)
            .orElseThrow(
                () ->
                    new AccessDeniedException(
                        "The calling application could not be identified from the token"));
    ServiceName declaredApp = serviceNameContext.getServiceName();
    if (declaredApp != null && declaredApp != callingApp.serviceName()) {
      throw new AccessDeniedException("X-Service-Name does not match the calling application");
    }
    if (!policy.isAllowed(operationId, callingApp, scopes)) {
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
