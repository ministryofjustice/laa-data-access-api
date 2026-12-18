package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validApplicationContent;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import io.swagger.v3.core.util.Yaml31;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataId;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataRepository;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteKind;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteRepository;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationHistoryResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.model.ApplicationSummaryResponse;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.AutoGrantedOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.DecisionStatusResponse;
import uk.gov.justice.laa.dstew.access.model.DomainEventType;
import uk.gov.justice.laa.dstew.access.model.ManualOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionStatusResponse;
import uk.gov.justice.laa.dstew.access.model.PotentialDuplicate;
import uk.gov.justice.laa.dstew.access.model.WorkListResponse;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationByIdQuery;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryEventResult;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryResult;
import uk.gov.justice.laa.dstew.access.query.application.history.FindApplicationHistoryQuery;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadRepository;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;
import uk.gov.justice.laa.dstew.access.testutils.SubmittedApplicationFixture;

@Testcontainers
@SpringBootTest(
    classes = DataAccessServiceAxonApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"feature.disable-security=false", "feature.enable-dev-token=false"})
@AutoConfigureTestRestTemplate
@Import({TestJwtDecoderConfig.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class CreateApplicationIntegrationTest {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @Autowired private TestRestTemplate restTemplate;

  @Autowired private ApplicationReadRepository applicationReadRepository;
  @Autowired private LinkedApplicationGroupReadRepository groupReadRepository;
  @Autowired private ApplicationGroupRouteRepository routeRepository;
  @Autowired private AxonConfiguration axonConfiguration;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private QueryGateway queryGateway;
  @Autowired private ApplicationDataRepository applicationDataRepository;

  @ParameterizedTest
  @CsvSource({
    "test-auto-grant-service-token, MANUAL",
    "test-auto-grant-service-token, AUTOGRANTED",
    "test-obo-without-role-token, MANUAL"
  })
  void givenAutoGrantOrOboCaller_whenReadingAndRecordingOutcome_thenSucceeds(
      String token, String outcome) {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "",
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    awaitProjection(applicationId);
    HttpHeaders serviceHeaders = headers(token);

    ResponseEntity<ApplicationResponse> read =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(serviceHeaders),
            ApplicationResponse.class);
    assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(read.getBody()).isNotNull();
    assertThat(read.getBody().getApplicationId()).isEqualTo(applicationId);

    Map<String, Object> request =
        "MANUAL".equals(outcome)
            ? Map.of("outcome", outcome)
            : Map.of("outcome", outcome, "certificate", Map.of("certificateNumber", "M2M-1"));
    ResponseEntity<String> write =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(request, serviceHeaders),
            String.class);

    assertThat(write.getStatusCode())
        .as("response: %s", write.getBody())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(awaitApplicationVersion(applicationId, 1L).getAutoGranted())
        .isEqualTo(AutoGrantedState.valueOf(outcome));
  }

  @Test
  void givenAppOnlyAutoGrantRole_whenCallingOtherEndpoints_thenReturnsForbidden() {
    String applicationPath = "/api/v0/applications/" + UUID.randomUUID();
    HttpHeaders serviceHeaders = headers(TestJwtDecoderConfig.AUTO_GRANT_BEARER_TOKEN);
    for (String path :
        List.of(
            "/api/v0/applications",
            applicationPath + "/certificate",
            applicationPath + "/history-search",
            applicationPath + "/notes",
            applicationPath + "/documents/" + UUID.randomUUID(),
            "/api/v0/work-list")) {
      assertThat(
              restTemplate
                  .exchange(path, HttpMethod.GET, new HttpEntity<>(serviceHeaders), String.class)
                  .getStatusCode())
          .as("GET %s", path)
          .isEqualTo(HttpStatus.FORBIDDEN);
    }
    for (String path : List.of(applicationPath + "/decision")) {
      assertThat(
              restTemplate
                  .exchange(
                      path,
                      HttpMethod.PATCH,
                      new HttpEntity<>(Map.of(), serviceHeaders),
                      String.class)
                  .getStatusCode())
          .as("PATCH %s", path)
          .isEqualTo(HttpStatus.FORBIDDEN);
    }
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/application-drafts",
                    new HttpEntity<>(Map.of(), serviceHeaders),
                    String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/application-drafts/" + UUID.randomUUID() + "/submit",
                    new HttpEntity<>(serviceHeaders),
                    String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
  }

  @ParameterizedTest
  @ValueSource(strings = {"test-other-service-token", "invalid-token", ""})
  void givenMissingAutoGrantPermission_whenReadingOrRecordingOutcome_thenDeniesAccess(
      String token) {
    String path = "/api/v0/applications/" + UUID.randomUUID();
    HttpHeaders requestHeaders = headers(token);
    if (token.isEmpty()) {
      requestHeaders.remove(HttpHeaders.AUTHORIZATION);
    }
    HttpStatus expected =
        TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN.equals(token)
            ? HttpStatus.FORBIDDEN
            : HttpStatus.UNAUTHORIZED;

    assertThat(
            restTemplate
                .exchange(path, HttpMethod.GET, new HttpEntity<>(requestHeaders), String.class)
                .getStatusCode())
        .isEqualTo(expected);
    assertThat(
            restTemplate
                .exchange(
                    path + "/auto-grant-outcome",
                    HttpMethod.PATCH,
                    new HttpEntity<>(
                        new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), requestHeaders),
                    String.class)
                .getStatusCode())
        .isEqualTo(expected);
  }

  @Test
  void givenCaseworkerWithoutDelegatedScope_whenReadingApplications_thenReturnsForbidden() {
    for (String path :
        List.of(
            "/api/v0/applications",
            "/api/v0/applications/" + UUID.randomUUID(),
            "/api/v0/applications/" + UUID.randomUUID() + "/documents/" + UUID.randomUUID())) {
      assertThat(
              restTemplate
                  .exchange(
                      path,
                      HttpMethod.GET,
                      new HttpEntity<>(headers(TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN)),
                      String.class)
                  .getStatusCode())
          .as("GET %s", path)
          .isEqualTo(HttpStatus.FORBIDDEN);
    }
  }

  @Test
  void openApiPublishesDraftDocumentTypeChangeWithoutChangingExistingDocumentRoutes()
      throws Exception {
    var response = restTemplate.getForEntity("/v3/api-docs", String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode openApi = new ObjectMapper().readTree(response.getBody());
    JsonNode paths = openApi.path("paths");
    JsonNode operation =
        paths.path("/api/v1/applications/{applicationId}/documents/{documentId}").path("patch");
    assertThat(operation.path("operationId").asText())
        .isEqualTo("updateApplicationDraftDocumentTypeV1");
    assertThat(operation.at("/security/0/BearerAuth").isArray()).isTrue();
    assertThat(operation.path("parameters").valueStream())
        .anySatisfy(
            parameter -> {
              assertThat(parameter.path("name").asText()).isEqualTo("X-Service-Name");
              assertThat(parameter.path("in").asText()).isEqualTo("header");
              assertThat(parameter.path("required").asBoolean()).isTrue();
            });
    assertThat(operation.at("/requestBody/required").asBoolean()).isTrue();
    assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
        .isEqualTo("#/components/schemas/UpdateApplicationDraftDocumentTypeV1Request");
    assertThat(operation.at("/responses/200/content/application~1json/schema/$ref").asText())
        .isEqualTo("#/components/schemas/UpdateApplicationDraftDocumentTypeV1Response");
    assertThat(operation.path("responses").properties().stream().map(Map.Entry::getKey))
        .contains("200", "400", "401", "403", "404", "409", "500");

    JsonNode schemas = openApi.at("/components/schemas");
    JsonNode request = schemas.path("UpdateApplicationDraftDocumentTypeV1Request");
    JsonNode result = schemas.path("UpdateApplicationDraftDocumentTypeV1Response");
    assertThat(request.path("required").valueStream().map(JsonNode::asText))
        .containsExactly("documentType");
    assertThat(result.path("required").valueStream().map(JsonNode::asText))
        .containsExactlyInAnyOrder("documentId", "documentType");
    assertThat(result.at("/properties/documentId/format").asText()).isEqualTo("uuid");
    JsonNode documentTypes = request.at("/properties/documentType/enum");
    assertThat(documentTypes.valueStream().map(JsonNode::asText))
        .contains("GATEWAY_EVIDENCE", "COURT_ORDER");
    assertThat(result.at("/properties/documentType/enum")).isEqualTo(documentTypes);

    assertThat(paths.path("/api/v0/applications/{id}/documents").has("post")).isTrue();
    assertThat(paths.path("/api/v0/applications/{applicationId}/documents/{documentId}").has("get"))
        .isTrue();
    assertThat(paths.path("/api/v0/prior-authorities/{priorAuthorityId}/documents").has("post"))
        .isTrue();
    assertThat(
            paths
                .path("/api/v0/prior-authorities/{priorAuthorityId}/documents/{documentId}")
                .properties()
                .stream()
                .map(Map.Entry::getKey))
        .contains("get", "patch", "delete");
  }

  @Test
  void givenAxonControllers_whenOpenApiRequested_thenDocumentsBearerSecuredEndpoints()
      throws Exception {
    ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody())
        .contains("\"openapi\":\"3.1")
        .contains("\"/api/v0/applications\"")
        .doesNotContain("\"/api/v0/individuals\"");

    JsonNode openApi = new ObjectMapper().readTree(response.getBody());
    assertThat(openApi.at("/components/securitySchemes/BearerAuth/type").asText())
        .isEqualTo("http");
    assertThat(openApi.at("/components/securitySchemes/BearerAuth/scheme").asText())
        .isEqualTo("bearer");
    assertThat(openApi.at("/components/securitySchemes/bearerAuth").isMissingNode()).isTrue();
    assertThat(openApi.at("/paths/~1api~1v0~1individuals").isMissingNode()).isTrue();
  }

  @Test
  void givenLegacyApplicationOperations_whenOpenApiRequested_thenTheyAreDeprecated()
      throws Exception {
    ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode served = new ObjectMapper().readTree(response.getBody());
    try (var bundledSpec =
        getClass().getClassLoader().getResourceAsStream("openapi/openapi.yaml")) {
      assertThat(bundledSpec).isNotNull();
      JsonNode bundled = Yaml31.mapper().readTree(bundledSpec);
      for (JsonNode spec : List.of(served, bundled)) {
        assertThat(spec.at("/paths/~1api~1v0~1applications/post/deprecated").asBoolean()).isTrue();
        assertThat(spec.at("/paths/~1api~1v0~1applications~1{id}/patch/deprecated").asBoolean())
            .isTrue();
        for (String operation :
            List.of(
                "/paths/~1api~1v0~1applications/get",
                "/paths/~1api~1v0~1applications~1{id}/get",
                "/paths/~1api~1v0~1applications~1{id}~1link/post")) {
          assertThat(spec.at(operation).isObject()).as(operation).isTrue();
          assertThat(spec.at(operation).path("deprecated").asBoolean()).as(operation).isFalse();
        }
      }
    }
  }

  @Test
  void legacyApplicationSwaggerMatchesPublishedBaseline() throws Exception {
    ObjectMapper mapper = new ObjectMapper();
    JsonNode openApi =
        mapper.readTree(restTemplate.getForEntity("/v3/api-docs", String.class).getBody());
    // Captured from the published document at the integration-branch base.
    try (var baseline =
        getClass().getResourceAsStream("/openapi/legacy-application-swagger.json")) {
      assertThat(baseline).isNotNull();
      assertThat(legacySwagger(openApi)).isEqualTo(mapper.readTree(baseline));
    }
  }

  private JsonNode legacySwagger(JsonNode openApi) {
    ObjectMapper mapper = new ObjectMapper();
    var snapshot = mapper.createObjectNode();
    var operations = snapshot.putObject("operations");
    operations.set("createApplication", openApi.at("/paths/~1api~1v0~1applications/post"));
    operations.set("createDraft", openApi.at("/paths/~1api~1v0~1application-drafts/post"));
    operations.set(
        "submitDraft",
        openApi.at("/paths/~1api~1v0~1application-drafts~1{applicationId}~1submit/post"));
    var schemas = snapshot.putObject("schemas");
    var refs = new java.util.ArrayDeque<String>();
    operations.findValues("$ref").forEach(ref -> refs.add(ref.asText()));
    while (!refs.isEmpty()) {
      String ref = refs.removeFirst();
      String prefix = "#/components/schemas/";
      if (!ref.startsWith(prefix)) {
        continue;
      }
      String name = ref.substring(prefix.length());
      if (schemas.has(name)) {
        continue;
      }
      JsonNode schema = openApi.at("/components/schemas/" + name);
      assertThat(schema.isMissingNode()).as("schema %s", name).isFalse();
      schemas.set(name, schema);
      schema.findValues("$ref").forEach(nested -> refs.add(nested.asText()));
    }
    return snapshot;
  }

  @Test
  void draftPutDocumentsSubmissionShapeWithoutRequiringItOnSave() throws Exception {
    ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode openApi = new ObjectMapper().readTree(response.getBody());
    JsonNode operation = openApi.at("/paths/~1api~1v1~1applications~1{applicationId}/put");
    assertThat(operation.path("description").asText()).contains("incomplete", "submission");
    assertThat(operation.at("/requestBody/content/application~1json/schema/$ref").asText())
        .isEqualTo("#/components/schemas/UpdateApplicationDraftV1Request");
    JsonNode schemas = openApi.at("/components/schemas");
    JsonNode update = schemas.path("UpdateApplicationDraftV1Request");
    JsonNode content = update.at("/properties/applicationContent");
    assertThat(content.path("description").asText()).contains("submission", "incomplete");
    assertThat(content.at("/anyOf/0/$ref").asText())
        .isEqualTo("#/components/schemas/ApplyApplicationContentV1");
    assertThat(content.at("/anyOf/1/type").asText()).isEqualTo("object");
    assertThat(content.at("/anyOf/1/required").isMissingNode()).isTrue();
    assertThat(update.at("/properties/stash").isMissingNode()).isFalse();
    JsonNode submission = schemas.path("ApplyApplicationContentV1");
    assertThat(submission.path("required").toString())
        .contains("submittedAt", "provider", "client", "proceedings");
    assertThat(submission.at("/properties/provider/$ref").asText())
        .isEqualTo("#/components/schemas/Provider");
    assertThat(submission.at("/properties/proceedings/items/$ref").asText())
        .isEqualTo("#/components/schemas/Proceeding");
    assertThat(schemas.at("/Client/properties/addresses/items/$ref").asText())
        .isEqualTo("#/components/schemas/Address");
    assertThat(schemas.at("/ApplicationCreateRequest/properties/applicationContent/$ref").asText())
        .isEqualTo("#/components/schemas/ApplyApplicationContentV1");
  }

  @Test
  void givenDraftApi_whenOpenApiRequested_thenPublishesV1AndV0DraftRoutesAndDeprecatesLegacyWrites()
      throws Exception {
    ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);
    JsonNode openApi = new ObjectMapper().readTree(response.getBody());

    assertThat(openApi.at("/paths/~1api~1v1~1applications/post").isMissingNode()).isFalse();
    assertThat(openApi.at("/paths/~1api~1v1~1applications~1{applicationId}/put").isMissingNode())
        .isFalse();
    assertThat(
            openApi
                .at("/paths/~1api~1v1~1applications~1{applicationId}~1submit/post")
                .isMissingNode())
        .isFalse();
    assertThat(openApi.at("/paths/~1api~1v2~1applications").isMissingNode()).isTrue();
    assertThat(
            openApi
                .at(
                    "/paths/~1api~1v1~1applications/post/requestBody/content/"
                        + "application~1json/schema/$ref")
                .asText())
        .endsWith("/CreateApplicationDraftV1Request");
    assertThat(
            openApi
                .at(
                    "/paths/~1api~1v1~1applications~1{applicationId}/put/requestBody/content/"
                        + "application~1json/schema/$ref")
                .asText())
        .endsWith("/UpdateApplicationDraftV1Request");
    assertThat(
            openApi
                .at(
                    "/paths/~1api~1v1~1applications~1{applicationId}~1submit/post/requestBody/"
                        + "content/application~1json/schema/$ref")
                .asText())
        .endsWith("/SubmitApplicationDraftV1Request");
    JsonNode createSchema = openApi.at("/components/schemas/CreateApplicationDraftV1Request");
    assertThat(createSchema.at("/required/0").asText()).isEqualTo("officeCode");
    assertThat(createSchema.at("/required").size()).isEqualTo(1);
    JsonNode createProperties = createSchema.path("properties");
    assertThat(createProperties.has("officeCode")).isTrue();
    assertThat(createProperties.has("stash")).isTrue();
    assertThat(createProperties.has("id")).isFalse();
    assertThat(createProperties.has("applicationContent")).isFalse();
    assertThat(createProperties.has("laaReference")).isFalse();
    assertThat(createProperties.has("potentialDuplicates")).isFalse();

    assertThat(openApi.at("/paths/~1api~1v0~1application-drafts/post").isMissingNode()).isFalse();
    assertThat(openApi.at("/paths/~1api~1v0~1application-drafts/post/deprecated").isMissingNode())
        .isTrue();
    assertThat(openApi.at("/paths/~1api~1v0~1applications/post/deprecated").asBoolean()).isTrue();
    assertThat(openApi.at("/paths/~1api~1v0~1applications~1{id}/patch/deprecated").asBoolean())
        .isTrue();

    try (var bundledSpec =
        getClass().getClassLoader().getResourceAsStream("openapi/openapi.yaml")) {
      assertThat(bundledSpec).isNotNull();
      JsonNode bundled = Yaml31.mapper().readTree(bundledSpec);
      JsonNode legacyCreate = openApi.at("/paths/~1api~1v0~1application-drafts/post");
      assertThat(legacyCreate.path("operationId").asText()).isEqualTo("saveApplicationDraft");
      assertThat(legacyCreate.path("summary").asText())
          .isEqualTo("Start or save an Application draft");
      assertThat(legacyCreate.path("parameters").size()).isEqualTo(2);
      assertThat(legacyCreate.at("/requestBody/content/application~1json/schema/$ref").asText())
          .endsWith("/CreateApplicationDraftRequest");
      assertThat(legacyCreate.at("/responses/201/description").asText())
          .isEqualTo("Application draft created");

      JsonNode legacySubmit =
          openApi.at("/paths/~1api~1v0~1application-drafts~1{applicationId}~1submit/post");
      assertThat(legacySubmit.path("operationId").asText()).isEqualTo("submitApplicationDraft");
      assertThat(legacySubmit.path("summary").asText())
          .isEqualTo("Submit an in-progress Application draft, sealing its content");
      assertThat(legacySubmit.path("requestBody").isMissingNode()).isTrue();
      assertThat(legacySubmit.path("parameters").size()).isEqualTo(2);
      assertThat(legacySubmit.at("/responses/200/content/application~1json/schema/$ref").asText())
          .endsWith("/SubmitApplicationDraftResponse");
      assertThat(legacySubmit.at("/responses/202/content/application~1json/schema/$ref").asText())
          .endsWith("/SubmitApplicationDraftResponse");

      JsonNode bundledLegacyCreate = bundled.at("/paths/~1api~1v0~1application-drafts/post");
      assertThat(bundledLegacyCreate.path("operationId").asText())
          .isEqualTo("saveApplicationDraft");
      assertThat(
              bundledLegacyCreate.at("/requestBody/content/application~1json/schema/$ref").asText())
          .endsWith("/CreateApplicationDraftRequest");
      JsonNode legacyCreateSchema = bundled.at("/components/schemas/CreateApplicationDraftRequest");
      assertThat(legacyCreateSchema.at("/allOf/0/required/0").asText()).isEqualTo("id");
      assertThat(legacyCreateSchema.at("/allOf/0/properties/id/description").asText())
          .isEqualTo("The unique reference used to identify the application.");
      assertThat(legacyCreateSchema.at("/allOf/1/$ref").asText())
          .endsWith("/SaveApplicationDraftRequest");
      JsonNode legacySubmitSchema =
          bundled.at("/paths/~1api~1v0~1application-drafts~1{applicationId}~1submit/post");
      assertThat(legacySubmitSchema.path("operationId").asText())
          .isEqualTo("submitApplicationDraft");
      assertThat(legacySubmitSchema.path("requestBody").isMissingNode()).isTrue();
      assertThat(
              legacySubmitSchema
                  .at("/responses/200/content/application~1json/schema/$ref")
                  .asText())
          .endsWith("/SubmitApplicationDraftResponse");
    }
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "SubmitPriorAuthorityDraftValidationRequest",
        "MakePriorAuthorityDecisionValidationRequest"
      })
  void givenDocumentationOnlySchema_whenOpenApiRequested_thenSchemaIsPublished(String name)
      throws Exception {
    ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode schemas = new ObjectMapper().readTree(response.getBody()).at("/components/schemas");
    assertThat(schemas.at("/" + name + "/oneOf").size()).isGreaterThan(1);
    assertThat(schemas.at("/" + name + "/oneOf/0/required").size()).isPositive();
    schemas
        .at("/" + name)
        .findValues("$ref")
        .forEach(
            ref ->
                assertThat(schemas.has(ref.asText().replace("#/components/schemas/", "")))
                    .as("referenced schema %s is published", ref.asText())
                    .isTrue());
  }

  @Test
  void givenAuthorizedCaseworker_whenCallingRemovedIndividualsEndpoint_thenReturnsNotFound() {
    ResponseEntity<String> response =
        restTemplate.exchange(
            "/api/v0/individuals", HttpMethod.GET, new HttpEntity<>(headers()), String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void givenLinkApplicationOperation_whenOpenApiRequested_thenRequestBodyExamplesArePresent()
      throws Exception {
    ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode openApi = new ObjectMapper().readTree(response.getBody());
    JsonNode examples =
        openApi.at(
            "/paths/~1api~1v0~1applications~1{id}~1link/post/requestBody/content/"
                + "application~1json/examples");

    assertThat(examples.has("firstTimeLink")).isTrue();
    assertThat(examples.at("/firstTimeLink/value/linkedGroupVersion").isMissingNode()).isTrue();
    assertThat(examples.at("/targetAlreadyLinked/value/linkedGroupVersion").asText())
        .isEqualTo("djE6bGlua2VkLWdyb3VwOjdjOWU2Njc5LTc0MjUtNDBkZS05NDRiLWUwN2ZjMWY5MGFlNzoy");
  }

  @Test
  void givenUnknownApplication_whenGetApplication_thenReturnsNotFound() {
    UUID applicationId = UUID.randomUUID();

    ResponseEntity<String> response =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody()).contains("No application found with ID: " + applicationId);
  }

  @Test
  void givenCreatedApplication_whenGetApplicationHistory_thenReturnsApiVisibleEvents() {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "",
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    awaitHistoryTypes(applicationId, "APPLICATION_CREATED");

    ResponseEntity<ApplicationHistoryResponse> response =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/history-search",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getEvents())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getApplicationId()).isEqualTo(applicationId);
              assertThat(event.getDomainEventType()).isEqualTo(DomainEventType.APPLICATION_CREATED);
              assertThat(event.getCreatedBy()).isEqualTo("CIVIL_APPLY");
              assertThat(event.getCreatedAt()).isNotNull();
            });
  }

  @Test
  void givenNonMatchingEventType_whenGetApplicationHistory_thenReturnsEmptyEvents() {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "",
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    awaitHistoryTypes(applicationId, "APPLICATION_CREATED");

    ResponseEntity<ApplicationHistoryResponse> response =
        restTemplate.exchange(
            "/api/v0/applications/"
                + applicationId
                + "/history-search?eventType=APPLICATION_UPDATED",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getEvents()).isEmpty();
  }

  @Test
  void givenMissingServiceName_whenGetApplicationHistory_thenReturnsBadRequest() {
    HttpHeaders headers = new HttpHeaders();
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);
    ResponseEntity<String> response =
        restTemplate.exchange(
            "/api/v0/applications/" + UUID.randomUUID() + "/history-search",
            HttpMethod.GET,
            new HttpEntity<>(headers),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void givenValidDraft_whenSubmitted_thenProjectsOwnedState() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, applyProceedingId);
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);

    UUID createdApplicationId =
        SubmittedApplicationFixture.create(restTemplate, "", headers, request);
    assertThat(createdApplicationId).isEqualTo(applicationId);
    ApplicationReadModel projected = awaitProjection(createdApplicationId);

    assertThat(projected.getApplicationId()).isEqualTo(createdApplicationId);
    assertThat(projected.getStatus()).isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED.name());
    assertThat(projected.getAutoGranted()).isEqualTo(AutoGrantedState.PENDING);
    assertThat(projected.getLaaReference()).isEqualTo("LAA-123");
    assertThat(projected.getOfficeCode()).isEqualTo("1A001B");
    assertThat(projected.getSchemaVersion()).isEqualTo(1);
    assertThat(projected.getPotentialDuplicates()).isEmpty();
    assertThat(projected.getProceedings())
        .singleElement()
        .satisfies(
            proceeding -> {
              assertThat(proceeding.getId()).isEqualTo(applyProceedingId);
              assertThat(proceeding.getLeadProceeding()).isTrue();
              assertThat(proceeding.getDescription()).isEqualTo("Care order");
            });

    assertThat(awaitHistory(createdApplicationId, 1))
        .singleElement()
        .satisfies(
            history -> {
              assertThat(history.eventType()).isEqualTo("APPLICATION_CREATED");
              assertThat(history.serviceName()).isEqualTo("CIVIL_APPLY");
            });

    assertThat(applicationDataRepository.findById(new ApplicationDataId(createdApplicationId, 0L)))
        .isPresent()
        .hasValueSatisfying(
            data -> assertThat(data.getPayload().laaReference()).isEqualTo("LAA-123"));

    var processors = axonConfiguration.getComponents(StreamingEventProcessor.class);
    assertThat(processors.get("application-projection")).isNotNull();
    assertThat(processors.get("lifecycle-stream")).isNotNull();
  }

  @Test
  void givenSubmittedApplication_whenMarkedReady_thenOnlyFalseOutcomeEntersManualList() {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "",
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    awaitProjection(applicationId);

    ResponseEntity<ApplicationResponse> directBeforeReady =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationResponse.class);
    assertThat(directBeforeReady.getBody()).isNotNull();
    assertThat(directBeforeReady.getBody().getAutoGranted())
        .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.PENDING);

    ResponseEntity<ApplicationSummaryResponse> before =
        restTemplate.exchange(
            "/api/v0/applications?status=APPLICATION_SUBMITTED&autoGranted=MANUAL",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationSummaryResponse.class);
    assertThat(before.getBody()).isNotNull();
    assertThat(before.getBody().getApplications())
        .extracting(application -> application.getApplicationId())
        .doesNotContain(applicationId);

    ManualOutcomeRequest request = new ManualOutcomeRequest(AutoGrantOutcome.MANUAL);
    ResponseEntity<Void> ready =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);
    assertThat(ready.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

    ApplicationReadModel projected = awaitApplicationVersion(applicationId, 1L);
    assertThat(projected.getStatus()).isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED.name());
    assertThat(projected.getAutoGranted()).isEqualTo(AutoGrantedState.MANUAL);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .untilAsserted(
            () -> {
              ResponseEntity<WorkListResponse> workList =
                  restTemplate.exchange(
                      "/api/v0/work-list",
                      HttpMethod.GET,
                      new HttpEntity<>(headers()),
                      WorkListResponse.class);
              assertThat(workList.getStatusCode()).isEqualTo(HttpStatus.OK);
              assertThat(workList.getBody()).isNotNull();
              assertThat(workList.getBody().getItems())
                  .extracting(item -> item.getItemId())
                  .contains(applicationId);
            });

    ResponseEntity<ApplicationResponse> direct =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationResponse.class);
    assertThat(direct.getBody()).isNotNull();
    assertThat(direct.getBody().getStatus()).isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED);
    assertThat(direct.getBody().getAutoGranted())
        .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL);

    ResponseEntity<ApplicationSummaryResponse> after =
        restTemplate.exchange(
            "/api/v0/applications?status=APPLICATION_SUBMITTED&autoGranted=MANUAL",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationSummaryResponse.class);
    assertThat(after.getBody()).isNotNull();
    assertThat(after.getBody().getApplications())
        .filteredOn(application -> application.getApplicationId().equals(applicationId))
        .singleElement()
        .satisfies(
            application ->
                assertThat(application.getAutoGranted())
                    .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL));

    ResponseEntity<Void> replay =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);
    assertThat(replay.getStatusCode()).isEqualTo(HttpStatus.OK);
  }

  @Test
  void givenSubmittedApplication_whenAutomaticallyGranted_thenCompleteDecisionIsRecorded() {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "",
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    ApplicationResponse created =
        restTemplate
            .exchange(
                "/api/v0/applications/" + applicationId,
                HttpMethod.GET,
                new HttpEntity<>(headers()),
                ApplicationResponse.class)
            .getBody();
    assertThat(created).isNotNull();
    var request =
        new AutoGrantedOutcomeRequest(
            AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "AUTO-2126"));

    ResponseEntity<Void> response =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    awaitApplicationVersion(applicationId, 1L);
    ApplicationResponse granted =
        restTemplate
            .exchange(
                "/api/v0/applications/" + applicationId,
                HttpMethod.GET,
                new HttpEntity<>(headers()),
                ApplicationResponse.class)
            .getBody();
    assertThat(granted).isNotNull();
    assertThat(granted.getAutoGranted())
        .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.AUTOGRANTED);
    assertThat(granted.getDecisionStatus()).isEqualTo(DecisionStatusResponse.GRANTED);
    assertThat(granted.getProceedings())
        .singleElement()
        .satisfies(
            proceeding ->
                assertThat(proceeding.getMeritsDecision())
                    .isEqualTo(MeritsDecisionStatusResponse.GRANTED));
    assertThat(applicationDataRepository.findById(new ApplicationDataId(applicationId, 1L)))
        .get()
        .extracting(data -> data.getPayload().certificate())
        .isEqualTo(Map.of("certificateNumber", "AUTO-2126"));

    ResponseEntity<Void> repeated =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);
    assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(applicationDataRepository.countByIdApplicationId(applicationId)).isEqualTo(2L);
  }

  @Test
  void givenVersionlessManualOutcome_whenMarkedReady_thenUsesCurrentApplication() {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "",
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));

    ResponseEntity<String> response =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), headers()),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
  }

  @Test
  void givenApplicationDraft_whenMarkedReady_thenReturnsUnprocessableEntity() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest submitted =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    ApplicationCreateRequest inProgress =
        submitted.toBuilder().status(ApplicationStatus.APPLICATION_IN_PROGRESS).build();
    var draft = SubmittedApplicationFixture.draft(inProgress);
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/application-drafts", new HttpEntity<>(draft, headers()), Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.CREATED);

    ResponseEntity<String> response =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), headers()),
            String.class);

    assertThat(response.getStatusCode().value()).isEqualTo(422);
  }

  @Test
  void givenAutomaticallyGrantedApplication_whenMarkedReady_thenReturnsConflict() {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "",
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    ResponseEntity<Void> autoGrantResponse =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(
                new AutoGrantedOutcomeRequest(
                    AutoGrantOutcome.AUTOGRANTED, java.util.Map.of("certificateNumber", "AUTO-1")),
                headers()),
            Void.class);
    assertThat(autoGrantResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

    ResponseEntity<String> response =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), headers()),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(response.getBody()).contains("incompatible auto-grant outcome");
  }

  @Test
  void givenSchemaInvalidDraft_whenSaved_thenReturnsBadRequestAndNoProjection() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest validRequest =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    var invalidContent = new java.util.HashMap<>(validRequest.getApplicationContent());
    invalidContent.remove("submittedAt");
    validRequest.setApplicationContent(invalidContent);

    ResponseEntity<String> response =
        restTemplate.postForEntity(
            "/api/v0/application-drafts",
            new HttpEntity<>(SubmittedApplicationFixture.draft(validRequest), headers()),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).contains("Generic Validation Error");
    assertThat(applicationReadRepository.findById(applicationId)).isEmpty();
  }

  @Test
  void givenApplicationContent_whenDraftSubmitted_thenCreatesStandaloneRouteOnly() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, applyProceedingId);

    UUID createdApplicationId =
        SubmittedApplicationFixture.create(restTemplate, "", headers(), request);
    ApplicationReadModel projected = awaitProjection(createdApplicationId);

    assertThat(projected.getLeadApplicationId()).isNull();
    await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .untilAsserted(
            () ->
                assertThat(routeRepository.findById(createdApplicationId))
                    .isPresent()
                    .hasValueSatisfying(
                        route -> {
                          assertThat(route.getRouteKind())
                              .isEqualTo(ApplicationGroupRouteKind.STANDALONE);
                          assertThat(route.getGroupId()).isNull();
                        }));
    assertThat(groupReadRepository.count()).isZero();
    assertThat(awaitHistory(createdApplicationId, 1))
        .singleElement()
        .satisfies(history -> assertThat(history.eventType()).isEqualTo("APPLICATION_CREATED"));
  }

  @Test
  void givenNoMatchingApplications_whenGetApplicationsFilteredByLaaReference_thenReturnsEmpty() {
    ResponseEntity<ApplicationSummaryResponse> response =
        restTemplate.exchange(
            "/api/v0/applications?laaReference=DOES-NOT-EXIST-12345",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationSummaryResponse.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getApplications()).isEmpty();
    assertThat(response.getBody().getPaging().getTotalRecords()).isZero();
  }

  @Test
  void givenCreatedApplication_whenGetApplications_thenReturnsSummary() {
    UUID applicationId = UUID.randomUUID();
    UUID createdApplicationId =
        SubmittedApplicationFixture.create(
            restTemplate,
            "",
            headers(),
            validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    awaitProjection(createdApplicationId);

    ResponseEntity<ApplicationSummaryResponse> response =
        restTemplate.exchange(
            "/api/v0/applications",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationSummaryResponse.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody().getApplications())
        .anySatisfy(
            summary -> {
              assertThat(summary.getApplicationId()).isEqualTo(createdApplicationId);
              assertThat(summary.getLaaReference()).isEqualTo("LAA-123");
              assertThat(summary.getIsLead()).isFalse();
              assertThat(summary.getClientFirstName()).isEqualTo("Ada");
              assertThat(summary.getClientLastName()).isEqualTo("Lovelace");
            });
  }

  @Test
  void
      givenApplicationWithPopulatedPotentialDuplicates_whenCreatedAndRetrieved_thenPotentialDuplicatesArePersisted() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    UUID duplicateId1 = UUID.randomUUID();
    UUID duplicateId2 = UUID.randomUUID();
    List<PotentialDuplicate> potentialDuplicates =
        List.of(
            PotentialDuplicate.builder()
                .applicationId(duplicateId1)
                .laaReference("LAA-00001")
                .legacyReference("LEGACY-001")
                .build(),
            PotentialDuplicate.builder()
                .applicationId(duplicateId2)
                .laaReference("LAA-00002")
                .legacyReference(null)
                .build());
    ApplicationCreateRequest request =
        ApplicationCreateRequest.builder()
            .id(applicationId)
            .status(ApplicationStatus.APPLICATION_SUBMITTED)
            .applicationContent(validApplicationContent(applicationId, applyProceedingId))
            .laaReference("LAA-123")
            .potentialDuplicates(potentialDuplicates)
            .build();

    SubmittedApplicationFixture.create(restTemplate, "", headers(), request);
    ApplicationReadModel projected = awaitProjection(applicationId);

    assertThat(projected.getApplicationId()).isEqualTo(applicationId);
    assertThat(projected.getPotentialDuplicates()).hasSize(2);
    assertThat(projected.getPotentialDuplicates().get(0).getApplicationId())
        .isEqualTo(duplicateId1);
    assertThat(projected.getPotentialDuplicates().get(0).getLaaReference()).isEqualTo("LAA-00001");
    assertThat(projected.getPotentialDuplicates().get(0).getLegacyReference())
        .isEqualTo("LEGACY-001");
    assertThat(projected.getPotentialDuplicates().get(1).getApplicationId())
        .isEqualTo(duplicateId2);
    assertThat(projected.getPotentialDuplicates().get(1).getLaaReference()).isEqualTo("LAA-00002");
    assertThat(projected.getPotentialDuplicates().get(1).getLegacyReference()).isNull();

    ResponseEntity<ApplicationResponse> getResponse =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationResponse.class);

    assertThat(getResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(getResponse.getBody()).isNotNull();
    assertThat(getResponse.getBody().getPotentialDuplicates()).hasSize(2);
    assertThat(getResponse.getBody().getPotentialDuplicates().get(0).getApplicationId())
        .isEqualTo(duplicateId1);
    assertThat(getResponse.getBody().getPotentialDuplicates().get(0).getLaaReference())
        .isEqualTo("LAA-00001");
  }

  private HttpHeaders headers() {
    return headers(TestJwtDecoderConfig.BEARER_TOKEN);
  }

  private HttpHeaders headers(String token) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(token);
    return headers;
  }

  private UUID applicationId(ResponseEntity<Void> response) {
    assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    assertThat(response.getHeaders().getLocation()).isNotNull();
    return UUID.fromString(
        response.getHeaders().getLocation().getPath().replace("/api/v0/applications/", ""));
  }

  private ResponseEntity<ApplicationHistoryResponse> getApplicationHistory(
      UUID applicationId, DomainEventType eventType) {
    String path = "/api/v0/applications/" + applicationId + "/history-search";
    if (eventType != null) {
      path += "?eventType=" + eventType.getValue();
    }
    return restTemplate.exchange(
        path, HttpMethod.GET, new HttpEntity<>(headers()), ApplicationHistoryResponse.class);
  }

  private ApplicationReadModel awaitProjection(UUID applicationId) {
    return await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(
            () ->
                queryGateway
                    .query(new FindApplicationByIdQuery(applicationId), ApplicationReadModel.class)
                    .join(),
            Objects::nonNull);
  }

  private ApplicationReadModel awaitApplicationVersion(UUID applicationId, long version) {
    return await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(
            () ->
                queryGateway
                    .query(new FindApplicationByIdQuery(applicationId), ApplicationReadModel.class)
                    .join(),
            application -> application != null && application.getApplicationVersion() == version);
  }

  private List<ApplicationHistoryEventResult> awaitHistory(UUID applicationId, int expectedCount) {
    return await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(() -> history(applicationId), history -> history.size() == expectedCount);
  }

  private List<ApplicationHistoryEventResult> awaitHistoryTypes(
      UUID applicationId, String... expectedEventTypes) {
    List<String> expected = List.of(expectedEventTypes);
    return await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(
            () -> history(applicationId),
            history ->
                history.stream().map(ApplicationHistoryEventResult::eventType).toList().size()
                        == expected.size()
                    && history.stream()
                        .map(ApplicationHistoryEventResult::eventType)
                        .collect(java.util.stream.Collectors.toSet())
                        .equals(java.util.Set.copyOf(expected)));
  }

  private List<ApplicationHistoryEventResult> history(UUID applicationId) {
    return queryGateway
        .query(
            new FindApplicationHistoryQuery(
                applicationId, List.of("APPLICATION_CREATED", "APPLICATION_UPDATED")),
            ApplicationHistoryResult.class)
        .join()
        .applicationHistoryEvents();
  }

  private void assertRejectedApplicationWasRolledBack(UUID applicationId) {
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isZero();
    assertThat(applicationDataRepository.countByIdApplicationId(applicationId)).isZero();
    assertThat(applicationReadRepository.findById(applicationId)).isEmpty();
    assertThat(history(applicationId)).isEmpty();
  }
}
