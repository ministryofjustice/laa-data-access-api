package uk.gov.justice.laa.dstew.access.config.interceptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.method.HandlerMethod;
import uk.gov.justice.laa.dstew.access.config.ServiceNameContext;
import uk.gov.justice.laa.dstew.access.controller.application.ApplicationAutoGrantOutcomeController;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionProperties;

class EndpointPermissionInterceptorTest {

  private final ServiceNameContext serviceNameContext = mock(ServiceNameContext.class);
  private final EndpointPermissionInterceptor interceptor =
      new EndpointPermissionInterceptor(
          new EndpointPermissionPolicy(
              new EndpointPermissionProperties(
                  Map.of("CM_AAU", Set.of("recordAutoGrantOutcome")), Set.of())),
          serviceNameContext);
  private HandlerMethod recordAutoGrantOutcome;

  @BeforeEach
  void setUp() throws NoSuchMethodException {
    Method method =
        ApplicationAutoGrantOutcomeController.class.getMethod(
            "recordAutoGrantOutcome", ServiceName.class, UUID.class, AutoGrantOutcomeRequest.class);
    recordAutoGrantOutcome =
        new HandlerMethod(mock(ApplicationAutoGrantOutcomeController.class), method);
  }

  @AfterEach
  void clearSecurityContext() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void givenCallerRoleListsOperation_whenHandled_thenContinues() {
    authenticateWithScope("access_as_user");
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_MANAGE);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
  }

  @Test
  void givenCallerRoleDoesNotListOperation_whenHandled_thenDenied() {
    authenticateWithScope("access_as_user");
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_DECIDE);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("recordAutoGrantOutcome");
  }

  @Test
  void givenNoServiceName_whenHandled_thenDenied() {
    authenticateWithScope("access_as_user");

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("calling application");
  }

  @Test
  void givenHandlerWithoutOperationId_whenHandled_thenDenied() throws NoSuchMethodException {
    authenticateWithScope("access_as_user");
    HandlerMethod undocumented =
        new HandlerMethod(this, EndpointPermissionInterceptorTest.class.getDeclaredMethod("setUp"));

    assertThatThrownBy(() -> preHandle(undocumented))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("no operation id");
  }

  @Test
  void givenTokenWithoutAccessScope_whenHandled_thenLeavesDecisionToExistingRules() {
    authenticateWithScope("something_else");

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
  }

  @Test
  void givenNonControllerHandler_whenHandled_thenContinues() {
    assertThat(preHandle(new Object())).isTrue();
  }

  private boolean preHandle(Object handler) {
    return interceptor.preHandle(
        new MockHttpServletRequest(), new MockHttpServletResponse(), handler);
  }

  private void authenticateWithScope(String scope) {
    Jwt jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject("user")
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(60))
            .claim("scp", scope)
            .build();
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt));
  }
}
