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
import org.mockito.ArgumentCaptor;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.method.HandlerMethod;
import uk.gov.justice.laa.dstew.access.config.ServiceNameContext;
import uk.gov.justice.laa.dstew.access.controller.application.ApplicationAutoGrantOutcomeController;
import uk.gov.justice.laa.dstew.access.exception.OpaUnavailableException;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.opa.OpaAuthorizationClient;
import uk.gov.justice.laa.dstew.access.security.opa.OpaAuthorizationInput;
import uk.gov.justice.laa.dstew.access.security.opa.OpaPermissionProperties;

class OpaEndpointPermissionInterceptorTest {

  private static final String MANAGE_CLIENT = "manage-client";
  private static final String DECIDE_CLIENT = "decide-client";

  private final ServiceNameContext serviceNameContext = mock(ServiceNameContext.class);
  private final OpaAuthorizationClient opaClient = mock(OpaAuthorizationClient.class);
  private final OpaEndpointPermissionInterceptor interceptor =
      new OpaEndpointPermissionInterceptor(
          new OpaPermissionProperties(
              "azp",
              Map.of(
                  ServiceName.CIVIL_MANAGE, Set.of(MANAGE_CLIENT),
                  ServiceName.CIVIL_DECIDE, Set.of(DECIDE_CLIENT)),
              null),
          opaClient,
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
  void givenOpaAllows_whenHandled_thenContinuesAndAsksWithTokenFacts() {
    authenticate("access_as_provider access_as_user", MANAGE_CLIENT, List.of("1A001B"));
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_MANAGE);
    when(opaClient.isAllowed(any())).thenReturn(true);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();

    ArgumentCaptor<OpaAuthorizationInput> input =
        ArgumentCaptor.forClass(OpaAuthorizationInput.class);
    verify(opaClient).isAllowed(input.capture());
    assertThat(input.getValue().operationId()).isEqualTo("recordAutoGrantOutcome");
    assertThat(input.getValue().callingApp()).isEqualTo("CIVIL_MANAGE");
    assertThat(input.getValue().scopes()).containsExactly("access_as_provider", "access_as_user");
    assertThat(input.getValue().officeCodes()).containsExactly("1A001B");
  }

  @Test
  void givenNoServiceNameHeader_whenHandled_thenUsesAppFromToken() {
    authenticate("access_as_user", MANAGE_CLIENT, null);
    when(opaClient.isAllowed(any())).thenReturn(true);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
  }

  @Test
  void givenOpaDenies_whenHandled_thenDenied() {
    authenticate("access_as_user", DECIDE_CLIENT, null);
    when(opaClient.isAllowed(any())).thenReturn(false);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("recordAutoGrantOutcome");
  }

  @Test
  void givenOpaIsUnavailable_whenHandled_thenFailsClosed() {
    authenticate("access_as_user", MANAGE_CLIENT, null);
    when(opaClient.isAllowed(any())).thenThrow(new OpaUnavailableException("down"));

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(OpaUnavailableException.class);
  }

  @Test
  void givenHeaderNamesAnotherApp_whenHandled_thenDeniedWithoutAskingOpa() {
    authenticate("access_as_user", DECIDE_CLIENT, null);
    when(serviceNameContext.getServiceName()).thenReturn(ServiceName.CIVIL_MANAGE);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("does not match");
    verify(opaClient, never()).isAllowed(any());
  }

  @Test
  void givenUnknownClientId_whenHandled_thenDeniedWithoutAskingOpa() {
    authenticate("access_as_user", "someone-else", null);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("calling application");
    verify(opaClient, never()).isAllowed(any());
  }

  @Test
  void givenTokenWithoutClientId_whenHandled_thenDenied() {
    authenticate("access_as_user", null, null);

    assertThatThrownBy(() -> preHandle(recordAutoGrantOutcome))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("calling application");
  }

  @Test
  void givenHandlerWithoutOperationId_whenHandled_thenDenied() throws NoSuchMethodException {
    authenticate("access_as_user", MANAGE_CLIENT, null);
    HandlerMethod undocumented =
        new HandlerMethod(
            this, OpaEndpointPermissionInterceptorTest.class.getDeclaredMethod("setUp"));

    assertThatThrownBy(() -> preHandle(undocumented))
        .isInstanceOf(AccessDeniedException.class)
        .hasMessageContaining("no operation id");
  }

  @Test
  void givenTokenWithoutAccessScope_whenHandled_thenLeavesDecisionToExistingRules() {
    authenticate("something_else", null, null);

    assertThat(preHandle(recordAutoGrantOutcome)).isTrue();
    verify(opaClient, never()).isAllowed(any());
  }

  @Test
  void givenNonControllerHandler_whenHandled_thenContinues() {
    assertThat(preHandle(new Object())).isTrue();
    verify(opaClient, never()).isAllowed(any());
  }

  private boolean preHandle(Object handler) {
    return interceptor.preHandle(
        new MockHttpServletRequest(), new MockHttpServletResponse(), handler);
  }

  private void authenticate(String scope, String clientId, List<String> accounts) {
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
    if (accounts != null) {
      jwt.claim("LAA_ACCOUNTS", accounts);
    }
    SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt.build()));
  }
}
