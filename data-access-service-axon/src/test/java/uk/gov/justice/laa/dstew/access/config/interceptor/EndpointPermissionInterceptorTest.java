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
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionProperties.Caller;

class EndpointPermissionInterceptorTest {

  private static final String MANAGE_CLIENT = "manage-client";
  private static final String DECIDE_CLIENT = "decide-client";

  private final ServiceNameContext serviceNameContext = mock(ServiceNameContext.class);
  private final EndpointPermissionInterceptor interceptor =
      new EndpointPermissionInterceptor(
          new EndpointPermissionPolicy(
              new EndpointPermissionProperties(
                  Set.of(),
                  "azp",
                  Map.of(
                      "CIVIL_MANAGE",
                      new Caller(
                          null,
                          Set.of(MANAGE_CLIENT),
                          Set.of("access_as_user"),
                          Set.of("recordAutoGrantOutcome"),
                          null),
                      "CIVIL_DECIDE",
                      new Caller(
                          null, Set.of(DECIDE_CLIENT), Set.of("access_as_user"), null, null)))),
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
    authenticate("access_as_user", MANAGE_CLIENT);
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_MANAGE);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
  }

  @Test
  void givenNoServiceNameHeader_whenHandled_thenUsesAppFromToken() {
    authenticate("access_as_user", MANAGE_CLIENT);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
  }

  @Test
  void givenCallerRoleDoesNotListOperation_whenHandled_thenDenied() {
    authenticate("access_as_user", DECIDE_CLIENT);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("recordAutoGrantOutcome");
  }

  @Test
  void givenHeaderNamesAnotherApp_whenHandled_thenDenied() {
    authenticate("access_as_user", DECIDE_CLIENT);
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_MANAGE);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("does not match");
  }

  @Test
  void givenUnknownClientId_whenHandled_thenDenied() {
    authenticate("access_as_user", "someone-else");
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_MANAGE);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("calling application");
  }

  @Test
  void givenTokenWithoutClientId_whenHandled_thenDenied() {
    authenticate("access_as_user", null);
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_MANAGE);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("calling application");
  }

  @Test
  void givenHandlerWithoutOperationId_whenHandled_thenDenied() throws NoSuchMethodException {
    authenticate("access_as_user", MANAGE_CLIENT);
    HandlerMethod undocumented =
        new HandlerMethod(this, EndpointPermissionInterceptorTest.class.getDeclaredMethod("setUp"));

    assertThatThrownBy(() -> preHandle(undocumented))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("no operation id");
  }

  @Test
  void givenTokenWithoutAccessScope_whenHandled_thenLeavesDecisionToExistingRules() {
    authenticate("something_else", null);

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

  private void authenticate(String scope, String clientId) {
    Jwt.Builder jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject("user")
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(60))
            .claim("scp", scope);
    if (clientId != null) {
      jwt.claim("azp", clientId);
    }
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build()));
  }
}
