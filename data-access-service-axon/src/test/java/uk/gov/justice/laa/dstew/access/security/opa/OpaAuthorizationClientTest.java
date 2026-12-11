package uk.gov.justice.laa.dstew.access.security.opa;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;
import uk.gov.justice.laa.dstew.access.exception.OpaUnavailableException;

class OpaAuthorizationClientTest {

  private static final String DECISION_URL = "http://opa/v1/data/authz/allow";
  private static final OpaAuthorizationInput INPUT =
      new OpaAuthorizationInput(
          "makeDecision", "CIVIL_DECIDE", Set.of("access_as_user"), List.of("1A001B"));

  private final RestClient.Builder builder = RestClient.builder().baseUrl("http://opa");
  private final MockRestServiceServer server = MockRestServiceServer.bindTo(builder).build();
  private final OpaAuthorizationClient client = new OpaAuthorizationClient(builder.build());

  @Test
  void givenOpaAllows_whenAsked_thenReturnsTrueAndSendsTheInput() {
    server
        .expect(requestTo(DECISION_URL))
        .andExpect(method(HttpMethod.POST))
        .andExpect(
            content()
                .json(
                    """
                    {"input": {
                      "operation_id": "makeDecision",
                      "calling_app": "CIVIL_DECIDE",
                      "scopes": ["access_as_user"],
                      "office_codes": ["1A001B"]}}
                    """))
        .andRespond(withSuccess("{\"result\": true}", MediaType.APPLICATION_JSON));

    assertThat(client.isAllowed(INPUT)).isTrue();
    server.verify();
  }

  @Test
  void givenOpaDenies_whenAsked_thenReturnsFalse() {
    server
        .expect(requestTo(DECISION_URL))
        .andRespond(withSuccess("{\"result\": false}", MediaType.APPLICATION_JSON));

    assertThat(client.isAllowed(INPUT)).isFalse();
  }

  @Test
  void givenOpaReturnsNoResult_whenAsked_thenFailsClosed() {
    server
        .expect(requestTo(DECISION_URL))
        .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.isAllowed(INPUT))
        .isInstanceOf(OpaUnavailableException.class)
        .hasMessageContaining("did not contain a decision");
  }

  @Test
  void givenOpaReturnsNonBooleanResult_whenAsked_thenFailsClosed() {
    server
        .expect(requestTo(DECISION_URL))
        .andRespond(withSuccess("{\"result\": \"yes\"}", MediaType.APPLICATION_JSON));

    assertThatThrownBy(() -> client.isAllowed(INPUT)).isInstanceOf(OpaUnavailableException.class);
  }

  @Test
  void givenOpaReturnsNoBody_whenAsked_thenFailsClosed() {
    server.expect(requestTo(DECISION_URL)).andRespond(withSuccess());

    assertThatThrownBy(() -> client.isAllowed(INPUT)).isInstanceOf(OpaUnavailableException.class);
  }

  @Test
  void givenOpaIsUnavailable_whenAsked_thenFailsClosed() {
    server.expect(requestTo(DECISION_URL)).andRespond(withServerError());

    assertThatThrownBy(() -> client.isAllowed(INPUT))
        .isInstanceOf(OpaUnavailableException.class)
        .hasMessageContaining("request failed")
        .hasCauseInstanceOf(org.springframework.web.client.RestClientException.class);
  }
}
