package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.test.context.TestPropertySource;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

@TestPropertySource(
    properties = {
      "ENDPOINT_PERMISSIONS_ENABLED=true",
      "CIVIL_APPLY_CLIENT_ID=" + TestJwtDecoderConfig.APPLY_CLIENT_ID,
      "CIVIL_DECIDE_CLIENT_ID=" + TestJwtDecoderConfig.DECIDE_CLIENT_ID,
      "CIVIL_MANAGE_CLIENT_ID=" + TestJwtDecoderConfig.MANAGE_CLIENT_ID,
      "DECIDE_AUTO_GRANT_CLIENT_ID=" + TestJwtDecoderConfig.AUTO_GRANT_CLIENT_ID,
      "endpoint-permissions.callers.CIVIL_MANAGE.scopes=" + TestJwtDecoderConfig.ACCESS_AS_USER
    })
class EndpointPermissionIntegrationTest extends BaseIntegrationTest {

  private static final String NOT_PERMITTED = "not permitted";
  private static final String NOT_IDENTIFIED = "could not be identified";
  private static final String HEADER_MISMATCH = "does not match";

  private static final String APPLICATION = "/api/v0/applications/" + UUID.randomUUID();
  private static final String APPLICATIONS = "/api/v0/applications";

  static Stream<Arguments> calls() {
    return Stream.of(
        Arguments.of(
            "app calls an endpoint it is granted",
            TestJwtDecoderConfig.DECIDE_USER_BEARER_TOKEN,
            "CIVIL_DECIDE",
            APPLICATION,
            null),
        Arguments.of(
            "app calls an endpoint it is not granted",
            TestJwtDecoderConfig.APPLY_USER_BEARER_TOKEN,
            "CIVIL_APPLY",
            APPLICATIONS,
            NOT_PERMITTED),
        Arguments.of(
            "header names a different app",
            TestJwtDecoderConfig.APPLY_USER_BEARER_TOKEN,
            "CIVIL_DECIDE",
            APPLICATION,
            HEADER_MISMATCH),
        Arguments.of(
            "token from an unknown client",
            TestJwtDecoderConfig.UNKNOWN_CLIENT_BEARER_TOKEN,
            "CIVIL_APPLY",
            APPLICATION,
            NOT_IDENTIFIED),
        Arguments.of(
            "token without a client id",
            TestJwtDecoderConfig.BEARER_TOKEN,
            "CIVIL_APPLY",
            APPLICATION,
            NOT_IDENTIFIED),
        Arguments.of(
            "token scope the app is not granted",
            TestJwtDecoderConfig.MANAGE_PROVIDER_BEARER_TOKEN,
            "CIVIL_MANAGE",
            APPLICATION,
            NOT_PERMITTED),
        Arguments.of(
            "auto-grant app-only token calls a granted endpoint",
            TestJwtDecoderConfig.AUTO_GRANT_BEARER_TOKEN,
            "CIVIL_DECIDE",
            APPLICATION,
            null));
  }

  @ParameterizedTest(name = "{0}")
  @MethodSource("calls")
  void givenCaller_whenCallingEndpoint_thenEndpointPermissionApplied(
      String description, String token, String serviceName, String path, String deniedReason) {
    HttpHeaders headers = headers();
    headers.setBearerAuth(token);
    headers.set("X-Service-Name", serviceName);

    ResponseEntity<String> response =
        restTemplate.exchange(path, HttpMethod.GET, new HttpEntity<>(headers), String.class);

    if (deniedReason == null) {
      assertThat(response.getStatusCode())
          .as("response: %s", response.getBody())
          .isEqualTo(HttpStatus.NOT_FOUND);
    } else {
      assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
      assertThat(response.getBody()).contains(deniedReason);
    }
  }
}
