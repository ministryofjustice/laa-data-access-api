package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import java.sql.Connection;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import tools.jackson.databind.ObjectMapper;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ApplicationCertificateResult;
import uk.gov.justice.laa.dstew.access.command.application.certificate.FindApplicationCertificateQuery;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.AutoGrantedOutcomeRequest;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;
import util.ProjectionAwaiter;

/** Full HTTP/Postgres/Axon integration tests for temporary certificate replacement. */
class ApplicationCertificateReplacementIntegrationTest extends BaseIntegrationTest {

  @Autowired private ObjectMapper objectMapper;

  @Autowired private QueryGateway queryGateway;

  private ProjectionAwaiter projectionAwaiter;

  private final List<UUID> createdApplicationIds = new ArrayList<>();

  @BeforeEach
  void initialiseProjectionAwaiter() {
    projectionAwaiter = new ProjectionAwaiter(queryGateway);
  }

  @AfterEach
  void cleanUpPersistedTestData() {
    for (UUID applicationId : createdApplicationIds) {
      // Retain event facts, but erase their erasable content and remove test-owned projections.
      jdbcTemplate.update(
          """
          UPDATE axon.event_content content
          SET content = '{}'::jsonb, erased_at = now()
          FROM axon.domain_event_entry event
          WHERE content.event_id = event.event_identifier
            AND event.aggregate_identifier = ?
            AND content.erased_at IS NULL
          """,
          applicationId.toString());
      jdbcTemplate.update("DELETE FROM axon.lifecycle_stream WHERE genesis_id = ?", applicationId);
      jdbcTemplate.update("DELETE FROM axon.work_list_item WHERE item_id = ?", applicationId);
      jdbcTemplate.update("DELETE FROM axon.work_item_route WHERE work_item_id = ?", applicationId);
      jdbcTemplate.update(
          "DELETE FROM axon.application_group_route WHERE application_id = ?", applicationId);
      jdbcTemplate.update(
          "DELETE FROM axon.application_list_index WHERE application_id = ?", applicationId);
      jdbcTemplate.queryForObject(
          "SELECT axon.delete_application_data_for_retention(?)", Long.class, applicationId);
      jdbcTemplate.update(
          "DELETE FROM axon.application_current_state WHERE application_id = ?", applicationId);
      assertThat(applicationProjectionRowCount(applicationId)).isZero();
    }
    createdApplicationIds.clear();
  }

  @Test
  void givenApplicationWithoutCertificate_whenReplacedRepeatedly_thenLatestObjectIsReturned()
      throws Exception {
    UUID applicationId = createApplication();
    Map<String, Object> initialApplication = applicationResponse(applicationId);
    String previous = "{\"previous\":\"certificate\"}";
    String replacement =
        "{\"nested\":{\"enabled\":true,\"count\":3,\"empty\":null},\"items\":[1,false,\"text\"]}";

    assertThat(putCertificate(applicationId, previous)).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(putCertificate(applicationId, replacement)).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(putCertificate(applicationId, replacement)).isEqualTo(HttpStatus.NO_CONTENT);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .untilAsserted(
            () ->
                assertThat(getCertificate(applicationId).getBody())
                    .isEqualTo(objectMapper.readValue(replacement, Map.class)));

    var response = getCertificate(applicationId);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isEqualTo(objectMapper.readValue(replacement, Map.class));
    assertThat(certificateUpdateCount(applicationId)).isEqualTo(3);
    await()
        .atMost(10, TimeUnit.SECONDS)
        .untilAsserted(
            () ->
                assertThat(
                        jdbcTemplate.queryForObject(
                            """
                            SELECT count(*)
                            FROM axon.lifecycle_stream lifecycle
                            JOIN axon.domain_event_entry event
                              ON event.event_identifier = lifecycle.event_identifier
                            WHERE lifecycle.genesis_id = ?
                              AND event.aggregate_identifier = ?
                              AND event.payload_type = 'access.ApplicationCertificateUpdated'
                            """,
                            Long.class,
                            applicationId,
                            applicationId.toString()))
                    .isEqualTo(3L));
    Map<String, Object> storedEvent = storedCertificateUpdate(applicationId);
    assertThat(storedEvent.get("payload").toString()).doesNotContain("certificate");
    assertThat(storedEvent.get("content").toString())
        .contains("\"nested\"", "\"items\"", "\"empty\": null");
    assertThat(storedEvent.get("metadata").toString())
        .contains(TestJwtDecoderConfig.CASEWORKER_ID.toString());
    await()
        .atMost(10, TimeUnit.SECONDS)
        .untilAsserted(
            () -> assertThat(applicationResponse(applicationId)).isEqualTo(initialApplication));
  }

  @Test
  void givenUnknownApplication_whenCertificateReplaced_thenReturnsNotFound() {
    assertThat(putCertificate(UUID.randomUUID(), "{\"certificate\":\"value\"}"))
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void givenProjectionCannotAdvance_whenCertificateReplaced_thenGetReturnsLatest()
      throws Exception {
    UUID applicationId = createApplication();
    String replacement = "{\"certificateNumber\":\"CURRENT\"}";
    try (Connection connection =
        Objects.requireNonNull(jdbcTemplate.getDataSource()).getConnection()) {
      connection.setAutoCommit(false);
      try (var lock =
          connection.prepareStatement(
              "SELECT application_id FROM axon.application_current_state"
                  + " WHERE application_id = ? FOR UPDATE")) {
        lock.setObject(1, applicationId);
        try (var rows = lock.executeQuery()) {
          assertThat(rows.next()).isTrue();
        }
      }
      try {
        assertThat(putCertificate(applicationId, replacement)).isEqualTo(HttpStatus.NO_CONTENT);
        var response = getCertificate(applicationId);
        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(response.getBody()).isEqualTo(objectMapper.readValue(replacement, Map.class));

        assertThat(
                queryGateway
                    .query(
                        new FindApplicationCertificateQuery(
                            applicationId, new OfficeCodeReadAccessScope(Set.of("1A001B"))),
                        ApplicationCertificateResult.class)
                    .join()
                    .certificate())
            .isEqualTo(objectMapper.readValue(replacement, Map.class));
        assertThat(
                queryGateway
                    .query(
                        new FindApplicationCertificateQuery(
                            applicationId, new OfficeCodeReadAccessScope(Set.of("OTHER"))),
                        ApplicationCertificateResult.class)
                    .join())
            .isNull();
        assertThat(
                queryGateway
                    .query(
                        new FindApplicationCertificateQuery(
                            applicationId, new OfficeCodeReadAccessScope(Set.of())),
                        ApplicationCertificateResult.class)
                    .join())
            .isNull();
      } finally {
        connection.rollback();
      }
    }
    await()
        .atMost(10, TimeUnit.SECONDS)
        .untilAsserted(
            () ->
                assertThat(
                        jdbcTemplate.queryForObject(
                            "SELECT application_data_version FROM axon.application_current_state"
                                + " WHERE application_id = ?",
                            Long.class,
                            applicationId))
                    .isGreaterThan(0L));
  }

  @Test
  void givenMissingApplicationOrCertificate_whenGettingCertificate_thenReturnsNotFound() {
    assertThat(getCertificate(UUID.randomUUID()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(getCertificate(createApplication()).getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void givenDecidedApplication_whenCertificateReplaced_thenDecisionStateIsUnchanged()
      throws Exception {
    UUID applicationId = createApplication();
    var decisionResponse =
        restTemplate.exchange(
            url("/api/v0/applications/" + applicationId + "/auto-grant-outcome"),
            HttpMethod.PATCH,
            new HttpEntity<>(
                new AutoGrantedOutcomeRequest(
                    AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "ORIGINAL")),
                headers()),
            Void.class);
    assertThat(decisionResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);
    Map<String, Object> initialApplication = applicationResponse(applicationId);

    String replacement = "{\"certificateNumber\":\"REPLACEMENT\",\"renewed\":true}";
    assertThat(putCertificate(applicationId, replacement)).isEqualTo(HttpStatus.NO_CONTENT);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .untilAsserted(
            () ->
                assertThat(getCertificate(applicationId).getBody())
                    .isEqualTo(objectMapper.readValue(replacement, Map.class)));
    assertThat(applicationResponse(applicationId)).isEqualTo(initialApplication);
  }

  @Test
  void givenUnauthenticatedCaller_whenCertificateReplaced_thenReturnsUnauthorized() {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.setContentType(MediaType.APPLICATION_JSON);

    var response =
        restTemplate.exchange(
            certificateUrl(UUID.randomUUID()),
            HttpMethod.PUT,
            new HttpEntity<>("{\"certificate\":\"value\"}", headers),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void givenMissingBody_whenCertificateReplaced_thenReturnsBadRequest() {
    var response =
        restTemplate.exchange(
            certificateUrl(UUID.randomUUID()),
            HttpMethod.PUT,
            new HttpEntity<>(null, headers()),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @ParameterizedTest
  @ValueSource(strings = {"[]", "\"certificate\"", "3", "true", "null"})
  void givenNonObjectBody_whenCertificateReplaced_thenReturnsBadRequest(String body) {
    assertThat(putCertificate(UUID.randomUUID(), body)).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  private UUID createApplication() {
    UUID applicationId = UUID.randomUUID();
    var response =
        restTemplate.postForEntity(
            url("/api/v0/applications"),
            new HttpEntity<>(
                validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers()),
            Void.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    createdApplicationIds.add(applicationId);
    projectionAwaiter.awaitApplication(applicationId);
    return applicationId;
  }

  private HttpStatus putCertificate(UUID applicationId, String json) {
    var response =
        restTemplate.exchange(
            certificateUrl(applicationId),
            HttpMethod.PUT,
            new HttpEntity<>(json, headers()),
            String.class);
    return HttpStatus.valueOf(response.getStatusCode().value());
  }

  private long certificateUpdateCount(UUID applicationId) {
    return jdbcTemplate.queryForObject(
        "SELECT count(*) FROM axon.domain_event_entry"
            + " WHERE aggregate_identifier = ?"
            + " AND payload_type = 'access.ApplicationCertificateUpdated'",
        Long.class,
        applicationId.toString());
  }

  private long applicationProjectionRowCount(UUID applicationId) {
    return jdbcTemplate.queryForObject(
        """
        SELECT
          (SELECT count(*) FROM axon.application_current_state WHERE application_id = ?)
          + (SELECT count(*) FROM axon.application_list_index WHERE application_id = ?)
          + (SELECT count(*) FROM axon.application_group_route WHERE application_id = ?)
          + (SELECT count(*) FROM axon.application_data WHERE application_id = ?)
          + (SELECT count(*) FROM axon.lifecycle_stream WHERE genesis_id = ?)
          + (SELECT count(*) FROM axon.work_list_item WHERE item_id = ?)
          + (SELECT count(*) FROM axon.work_item_route WHERE work_item_id = ?)
          + (
            SELECT count(*)
            FROM axon.event_content content
            JOIN axon.domain_event_entry event ON event.event_identifier = content.event_id
            WHERE event.aggregate_identifier = ?
              AND content.erased_at IS NULL
          )
        """,
        Long.class,
        applicationId,
        applicationId,
        applicationId,
        applicationId,
        applicationId,
        applicationId,
        applicationId,
        applicationId.toString());
  }

  private Map<String, Object> storedCertificateUpdate(UUID applicationId) {
    return jdbcTemplate.queryForMap(
        "SELECT convert_from(e.payload, 'UTF8') AS payload,"
            + " convert_from(e.meta_data, 'UTF8') AS metadata,"
            + " c.content::text AS content"
            + " FROM axon.domain_event_entry e"
            + " JOIN axon.event_content c ON c.event_id = e.event_identifier"
            + " WHERE e.aggregate_identifier = ?"
            + " AND e.payload_type = 'access.ApplicationCertificateUpdated'"
            + " ORDER BY e.sequence_number DESC LIMIT 1",
        applicationId.toString());
  }

  private Map<String, Object> applicationResponse(UUID applicationId) {
    return restTemplate
        .exchange(
            url("/api/v0/applications/" + applicationId),
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            Map.class)
        .getBody();
  }

  private org.springframework.http.ResponseEntity<Map> getCertificate(UUID applicationId) {
    return restTemplate.exchange(
        certificateUrl(applicationId), HttpMethod.GET, new HttpEntity<>(headers()), Map.class);
  }

  private String certificateUrl(UUID applicationId) {
    return url("/api/v0/applications/" + applicationId + "/certificate");
  }
}
