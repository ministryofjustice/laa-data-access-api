package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUpdatedEvent;
import uk.gov.justice.laa.dstew.access.eventcontent.EventContentStore;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"feature.enable-dev-token=true"})
@AutoConfigureTestRestTemplate
@Import({TestJwtDecoderConfig.class, ApplicationDraftV2IntegrationTest.FixtureConfig.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApplicationDraftV2IntegrationTest {
  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @LocalServerPort private int port;
  @Autowired private TestRestTemplate restTemplate;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private EventContentStore eventContentStore;
  @Autowired private CommandGateway commandGateway;

  @Command
  record FixtureCommand(UUID id) {}

  static class FixtureHandler {
    @CommandHandler
    void handle(FixtureCommand command, EventAppender events) {
      events.append(
          new ApplicationDraftUpdatedEvent(command.id(), Instant.parse("2026-01-02T10:00:00Z")));
    }
  }

  @TestConfiguration
  static class FixtureConfig {
    @Bean
    FixtureHandler fixtureHandler() {
      return new FixtureHandler();
    }
  }

  @Test
  void draftUpdateEventStoresRetainedFacts() {
    UUID id = UUID.fromString("00000000-0000-0000-0000-000000000001");
    commandGateway.sendAndWait(new FixtureCommand(id));
    String payload =
        jdbcTemplate.queryForObject(
            "SELECT convert_from(payload, 'UTF8') FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                + " AND payload_type = 'access.ApplicationDraftUpdated'",
            String.class,
            id.toString());
    assertThat(objectMapper.readTree(payload).path("applicationId").asText())
        .isEqualTo(id.toString());
    assertThat(objectMapper.readTree(payload).path("occurredAt").asText())
        .isEqualTo("2026-01-02T10:00:00Z");
  }

  @Test
  void incompleteDraftCanBeReadImmediatelyUsingLocation() {
    UUID suppliedId = UUID.randomUUID();
    ResponseEntity<String> created =
        create(
            Map.of(
                "id", suppliedId.toString(),
                "applicationContent", Map.of("incomplete", true),
                "metadata", Map.of("errors", Map.of("name", "required"))),
            TestJwtDecoderConfig.BEARER_TOKEN);

    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    JsonNode saved = objectMapper.readTree(created.getBody());
    assertThat(saved.path("applicationId").asText()).isNotEqualTo(suppliedId.toString());
    assertThat(saved.path("draftVersion").asLong()).isZero();
    assertThat(created.getHeaders().getLocation().getPath())
        .isEqualTo("/api/v0/applications/" + saved.path("applicationId").asText());
    ResponseEntity<String> read =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN);
    assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    JsonNode draft = objectMapper.readTree(read.getBody());
    assertThat(draft.path("applicationId").asText())
        .isEqualTo(saved.path("applicationId").asText());
    assertThat(draft.path("draftVersion").asLong()).isZero();
    assertThat(draft.path("applicationContent").path("incomplete").asBoolean()).isTrue();
    assertThat(draft.path("applicationContent").has("id")).isFalse();
    assertThat(draft.path("metadata").path("errors").path("name").asText()).isEqualTo("required");
  }

  @Test
  void repeatingCreateGeneratesAnotherDraft() {
    Map<String, Object> body = Map.of("applicationContent", Map.of());
    ResponseEntity<String> first = create(body, TestJwtDecoderConfig.BEARER_TOKEN);
    ResponseEntity<String> second = create(body, TestJwtDecoderConfig.BEARER_TOKEN);
    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(objectMapper.readTree(first.getBody()).path("applicationId").asText())
        .isNotEqualTo(objectMapper.readTree(second.getBody()).path("applicationId").asText());
    assertThat(
            get(first.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(
            get(second.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }

  @Test
  void providersAndCaseworkersCanReadDraftAcrossOfficesButOtherCallersCannot() {
    assertThat(
            create(
                    Map.of("applicationContent", Map.of()),
                    TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    ResponseEntity<String> created =
        create(
            Map.of("applicationContent", Map.of("provider", Map.of("officeCode", "1A001B"))),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    URI location = created.getHeaders().getLocation();
    assertThat(get(location, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(get(location, TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(get(location, TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(get(location, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void erasedDraftContentCannotBeRecoveredFromReadCopies() {
    ResponseEntity<String> created =
        create(
            Map.of(
                "applicationContent",
                Map.of("secret", "value"),
                "metadata",
                Map.of("errors", "secret-error")),
            TestJwtDecoderConfig.BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    Map<String, Object> row =
        jdbcTemplate.queryForMap(
            "SELECT e.event_identifier, convert_from(e.payload, 'UTF8') AS payload, c.content::text AS content"
                + " FROM axon.domain_event_entry e JOIN axon.event_content c ON c.event_id = e.event_identifier"
                + " WHERE e.aggregate_identifier = ? AND e.payload_type = 'access.ApplicationDraftStarted'",
            id);
    assertThat(row.get("payload").toString()).contains(id).doesNotContain("secret", "secret-error");
    assertThat(row.get("content").toString()).contains("secret", "secret-error");
    eventContentStore.erase(List.of((String) row.get("event_identifier")));
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE event_identifier = ?",
                Integer.class,
                row.get("event_identifier")))
        .isEqualTo(1);
  }

  @Test
  void unversionedWritesCannotAlterOrSubmitNewDrafts() {
    ResponseEntity<String> created =
        create(
            Map.of("applicationContent", Map.of("incomplete", true)),
            TestJwtDecoderConfig.BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    String base = "http://localhost:" + port;
    ResponseEntity<String> update =
        restTemplate.exchange(
            base + "/api/v2/application-drafts/" + id,
            HttpMethod.PUT,
            new HttpEntity<>(
                Map.of("applicationContent", Map.of("changed", true)),
                headers(TestJwtDecoderConfig.BEARER_TOKEN)),
            String.class);
    assertThat(update.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    for (String version : List.of("v0", "v2")) {
      ResponseEntity<String> submit =
          restTemplate.postForEntity(
              base + "/api/" + version + "/application-drafts/" + id + "/submit",
              new HttpEntity<>(headers(TestJwtDecoderConfig.BEARER_TOKEN)),
              String.class);
      assertThat(submit.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
    JsonNode draft =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN).getBody());
    assertThat(draft.path("applicationContent").path("incomplete").asBoolean()).isTrue();
    assertThat(draft.path("applicationContent").has("changed")).isFalse();
  }

  private ResponseEntity<String> create(Map<String, Object> body, String token) {
    return restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v2/application-drafts",
        new HttpEntity<>(body, headers(token)),
        String.class);
  }

  private ResponseEntity<String> get(URI location, String token) {
    return restTemplate.exchange(
        location, HttpMethod.GET, new HttpEntity<>(headers(token)), String.class);
  }

  private HttpHeaders headers(String token) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.setContentType(MediaType.APPLICATION_JSON);
    if (token != null) {
      headers.setBearerAuth(token);
    }
    return headers;
  }
}
