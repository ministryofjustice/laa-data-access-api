package uk.gov.justice.laa.dstew.access.bdd.support;

import static net.serenitybdd.rest.SerenityRest.given;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.restassured.builder.RequestSpecBuilder;
import io.restassured.config.LogConfig;
import io.restassured.config.RestAssuredConfig;
import io.restassured.http.ContentType;
import io.restassured.http.Header;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.HashMap;
import java.util.Map;
import uk.gov.justice.laa.dstew.access.bdd.config.BddConfiguration;

public final class ApiClient {
  private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
  private static final String JSON_UTF_8 = ContentType.JSON.withCharset("UTF-8");
  private final BddConfiguration configuration;
  private RequestSpecification specification;

  public ApiClient(BddConfiguration configuration) {
    this.configuration = configuration;
  }

  public void useBearerToken(String token) {
    specification =
        new RequestSpecBuilder()
            .setBaseUri(configuration.baseUrl())
            .setConfig(
                RestAssuredConfig.config()
                    .logConfig(LogConfig.logConfig().blacklistHeader("Authorization")))
            .addHeader("Authorization", "Bearer " + token)
            .addHeader("X-Service-Name", configuration.serviceName())
            .addHeader("X-Schema-Version", configuration.schemaVersion())
            .build();
  }

  public ApiResponse get(String path) {
    return response(request().get(path));
  }

  public ApiResponse post(String path) {
    return response(request().post(path));
  }

  public ApiResponse post(String path, Object body) {
    return response(jsonRequest(body).post(path));
  }

  public ApiResponse postMultipart(
      String path, String fileName, byte[] contents, Map<String, String> fields) {
    RequestSpecification multipart =
        request().multiPart("file", fileName, contents, "application/pdf");
    fields.forEach(multipart::multiPart);
    return response(multipart.post(path));
  }

  public ApiResponse patch(String path, Object body) {
    return response(jsonRequest(body).patch(path));
  }

  public ApiResponse put(String path, Object body) {
    return response(jsonRequest(body).put(path));
  }

  public ApiResponse delete(String path) {
    return response(request().delete(path));
  }

  private RequestSpecification request() {
    return given().spec(specification);
  }

  private RequestSpecification jsonRequest(Object body) {
    try {
      return request().contentType(JSON_UTF_8).body(OBJECT_MAPPER.writeValueAsString(body));
    } catch (JsonProcessingException exception) {
      throw new IllegalStateException("Could not serialise request body", exception);
    }
  }

  private ApiResponse response(Response response) {
    try {
      String text = response.asString();
      JsonNode body =
          text.isBlank() ? OBJECT_MAPPER.createObjectNode() : OBJECT_MAPPER.readTree(text);
      Map<String, String> headers = new HashMap<>();
      for (Header header : response.headers()) {
        headers.merge(header.getName().toLowerCase(), header.getValue(), (a, b) -> a + ", " + b);
      }
      return new ApiResponse(response.statusCode(), headers, body);
    } catch (Exception exception) {
      throw new IllegalStateException(
          "Could not parse HTTP response " + response.statusCode(), exception);
    }
  }
}
