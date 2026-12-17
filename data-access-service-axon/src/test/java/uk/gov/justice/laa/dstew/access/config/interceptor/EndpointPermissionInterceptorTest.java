package uk.gov.justice.laa.dstew.access.config.interceptor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.lang.reflect.Method;
import java.time.Instant;
import java.util.List;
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
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;

class EndpointPermissionInterceptorTest {

  private static final String MANAGE_CLIENT = "manage-client";
  private static final String DECIDE_CLIENT = "decide-client";
  private static final String AUTO_GRANT_CLIENT = "auto-grant-client";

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
                          null,
                          Set.of("access_as_user"),
                          Set.of("recordAutoGrantOutcome"),
                          null),
                      "CIVIL_DECIDE",
                      new Caller(
                          null, Set.of(DECIDE_CLIENT), null, Set.of("access_as_user"), null, null),
                      "DECIDE_AUTO_GRANT",
                      new Caller(
                          ServiceName.CIVIL_DECIDE,
                          Set.of(AUTO_GRANT_CLIENT),
                          Set.of(SecurityHelper.DECIDE_AUTO_GRANT_ROLE),
                          null,
                          Set.of("recordAutoGrantOutcome"),
                          null)))),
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
    verify(serviceNameContext).setServiceName(ServiceName.CIVIL_MANAGE);
  }

  @Test
  void givenNoServiceNameHeader_whenHandled_thenRecordsAppFromToken() {
    authenticate("access_as_user", MANAGE_CLIENT);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
    verify(serviceNameContext).setServiceName(ServiceName.CIVIL_MANAGE);
  }

  @Test
  void givenCallerRoleDoesNotListOperation_whenHandled_thenDenied() {
    authenticate("access_as_user", DECIDE_CLIENT);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("recordAutoGrantOutcome");
    verify(serviceNameContext, never()).setServiceName(any());
  }

  @Test
  void givenHeaderNamesAnotherApp_whenHandled_thenDenied() {
    authenticate("access_as_user", MANAGE_CLIENT);
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_DECIDE);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("does not match");
    verify(serviceNameContext, never()).setServiceName(any());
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
  void givenAutoGrantAppOnlyToken_whenHandled_thenContinues() {
    authenticateApp(AUTO_GRANT_CLIENT, SecurityHelper.DECIDE_AUTO_GRANT_ROLE);
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_DECIDE);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
    verify(serviceNameContext).setServiceName(ServiceName.CIVIL_DECIDE);
  }

  @Test
  void givenAppOnlyTokenFromUnknownClient_whenHandled_thenDenied() {
    authenticateApp("someone-else", SecurityHelper.DECIDE_AUTO_GRANT_ROLE);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("calling application");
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
    Jwt.Builder jwt = jwt(clientId).claim("scp", scope);
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build()));
  }

  private void authenticateApp(String clientId, String appRole) {
    Jwt.Builder jwt = jwt(clientId).claim("roles", List.of(appRole));
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build()));
  }

  private static Jwt.Builder jwt(String clientId) {
    Jwt.Builder jwt =
        Jwt.withTokenValue("token")
            .header("alg", "none")
            .subject("user")
            .issuedAt(Instant.now())
            .expiresAt(Instant.now().plusSeconds(60));
    if (clientId != null) {
      jwt.claim("azp", clientId);
    }
    return jwt;
  }
}
