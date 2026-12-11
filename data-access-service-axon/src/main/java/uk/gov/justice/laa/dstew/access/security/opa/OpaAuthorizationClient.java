package uk.gov.justice.laa.dstew.access.security.opa;

import java.util.Map;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import uk.gov.justice.laa.dstew.access.exception.OpaUnavailableException;

/** Asks the OPA sidecar whether a call is allowed. Any failure to get a decision is an error. */
public class OpaAuthorizationClient {

  private static final String DECISION_PATH = "/v1/data/authz/allow";

  private final RestClient restClient;

  public OpaAuthorizationClient(RestClient restClient) {
    this.restClient = restClient;
  }

  /**
   * Whether OPA allows the call.
   *
   * @throws OpaUnavailableException when OPA cannot be reached or does not answer with a boolean
   */
  public boolean isAllowed(OpaAuthorizationInput input) {
    JsonNode response;
    try {
      response =
          restClient
              .post()
              .uri(DECISION_PATH)
              .body(toRequest(input))
              .retrieve()
              .body(JsonNode.class);
    } catch (RestClientException exception) {
      throw new OpaUnavailableException("OPA authorization request failed", exception);
    }
    JsonNode result = response == null ? null : response.get("result");
    if (result == null || !result.isBoolean()) {
      throw new OpaUnavailableException("OPA authorization response did not contain a decision");
    }
    return result.booleanValue();
  }

  private static Map<String, Object> toRequest(OpaAuthorizationInput input) {
    return Map.of(
        "input",
        Map.of(
            "operation_id", input.operationId(),
            "calling_app", input.callingApp(),
            "scopes", input.scopes(),
            "office_codes", input.officeCodes()));
  }
}
