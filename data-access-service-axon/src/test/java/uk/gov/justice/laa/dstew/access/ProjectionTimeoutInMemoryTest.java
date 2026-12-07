package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationLinkRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationLinkType;
import uk.gov.justice.laa.dstew.access.model.ApplicationResponse;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.DecisionStatus;
import uk.gov.justice.laa.dstew.access.model.EventHistoryRequest;
import uk.gov.justice.laa.dstew.access.model.MakeDecisionProceedingRequest;
import uk.gov.justice.laa.dstew.access.model.MakeDecisionRequest;
import uk.gov.justice.laa.dstew.access.model.ManualOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionDetailsRequest;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionStatus;
import uk.gov.justice.laa.dstew.access.model.WorkListAssignRequest;
import uk.gov.justice.laa.dstew.access.testsupport.InMemoryEventContentStoreConfig;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

/**
 * Verifies behaviour while the application-projection tracking processor is stopped: writes commit
 * without waiting for the projection, Application reads come from the aggregate so they see the
 * write at once, and repeated deliveries are still idempotent.
 *
 * <p>Uses a separate Spring context with a 200 ms projection timeout so any remaining projection
 * wait completes in well under one second. {@code @DirtiesContext} discards the stopped processor
 * after the class so it cannot leak into other test contexts.
 */
@SpringBootTest(
    classes = DataAccessServiceAxonApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.flyway.enabled=false",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.jpa.properties.hibernate.default_schema=PUBLIC",
      "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
      "spring.datasource.url=jdbc:h2:mem:axon-timeout;DB_CLOSE_DELAY=-1",
      "application.projection.timeout=200ms"
    })
@AutoConfigureTestRestTemplate
@Import({TestJwtDecoderConfig.class, InMemoryEventContentStoreConfig.class})
@DirtiesContext(methodMode = DirtiesContext.MethodMode.AFTER_METHOD)
class ProjectionTimeoutInMemoryTest {

  @Autowired private TestRestTemplate restTemplate;

  @Autowired private AxonConfiguration axonConfiguration;

  @Autowired private JdbcTemplate jdbcTemplate;

  @Test
  void givenNoProjectedMembers_whenApplicationsAreLinked_thenDetailReturnsCurrentGroupAndLabels() {
    var processors = axonConfiguration.getComponents(StreamingEventProcessor.class);
    for (String name :
        List.of(
            "application-projection",
            "application-list-index-projection",
            "linked-application-group-projection",
            "lifecycle-stream")) {
      processors.get(name).shutdown().join();
    }
    UUID source = UUID.randomUUID();
    UUID target = UUID.randomUUID();
    var headers = headers();
    for (UUID id : List.of(source, target)) {
      assertThat(
              restTemplate
                  .postForEntity(
                      "/api/v0/applications",
                      new HttpEntity<>(
                          validCreateApplicationRequest(id, UUID.randomUUID()), headers),
                      Void.class)
                  .getStatusCode())
          .isEqualTo(HttpStatus.CREATED);
    }
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/applications/" + source + "/link",
                    new HttpEntity<>(
                        new ApplicationLinkRequest()
                            .applicationId(target)
                            .linkType(ApplicationLinkType.FAMILY),
                        headers),
                    Void.class)
                .getStatusCode()
                .is2xxSuccessful())
        .isTrue();
    var sourceDetail = readLinkedDetail(source, headers);
    var targetDetail = readLinkedDetail(target, headers);
    assertThat(sourceDetail.getLinkedGroupVersion())
        .isNotNull()
        .isEqualTo(targetDetail.getLinkedGroupVersion());
    assertThat(sourceDetail.getIsLead()).isNotEqualTo(targetDetail.getIsLead());
    assertThat(sourceDetail.getLinkedApplications())
        .singleElement()
        .satisfies(
            member -> {
              assertThat(member.getApplicationId()).isEqualTo(target);
              assertThat(member.getClientFirstName())
                  .isEqualTo(targetDetail.getClient().getFirstName());
              assertThat(member.getLaaReference()).isEqualTo(targetDetail.getLaaReference());
              assertThat(member.getStatus()).isEqualTo(targetDetail.getStatus());
            });
    assertThat(targetDetail.getLinkedApplications())
        .singleElement()
        .satisfies(member -> assertThat(member.getApplicationId()).isEqualTo(source));
  }

  private ApplicationResponse readLinkedDetail(UUID id, HttpHeaders headers) {
    var response =
        restTemplate.exchange(
            "/api/v0/applications/" + id,
            HttpMethod.GET,
            new HttpEntity<>(headers),
            ApplicationResponse.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    return response.getBody();
  }

  @Test
  void givenStoppedProjectionProcessor_whenPostApplication_thenReturnsCreatedAndIsReadable() {
    // Stop the projection processor so the command is never reflected in the read model.
    StreamingEventProcessor processor =
        axonConfiguration
            .getComponents(StreamingEventProcessor.class)
            .get("application-projection");
    processor.shutdown().join();

    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);

    long startMs = System.currentTimeMillis();
    ResponseEntity<Void> response =
        restTemplate.postForEntity(
            "/api/v0/applications", new HttpEntity<>(request, headers), Void.class);
    long elapsedMs = System.currentTimeMillis() - startMs;

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.getHeaders().getLocation()).isNotNull();
    assertThat(response.getHeaders().getLocation().getPath())
        .isEqualTo("/api/v0/applications/" + applicationId);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM domain_event_entry "
                    + "WHERE aggregate_identifier = ? AND sequence_number = 0",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(1);

    assertThat(elapsedMs).isLessThan(3_000L);

    ResponseEntity<ApplicationResponse> readBeforeProjection =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers),
            ApplicationResponse.class);

    assertThat(readBeforeProjection.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(readBeforeProjection.getBody()).isNotNull();
    assertThat(readBeforeProjection.getBody().getApplicationId()).isEqualTo(applicationId);
  }

  @Test
  void givenProjectionLagAfterManualReadiness_whenDeliveryIsRepeated_thenNoSecondEventIsAppended() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest createRequest =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    HttpHeaders headers = headers();
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/applications", new HttpEntity<>(createRequest, headers), Void.class)
                .getStatusCode())
        .isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    awaitApplicationProjection(applicationId, headers);

    StreamingEventProcessor processor =
        axonConfiguration
            .getComponents(StreamingEventProcessor.class)
            .get("application-projection");
    processor.shutdown().join();
    ManualOutcomeRequest readyRequest = new ManualOutcomeRequest(AutoGrantOutcome.MANUAL);
    HttpEntity<ManualOutcomeRequest> readyEntity = new HttpEntity<>(readyRequest, headers);

    ResponseEntity<Void> first =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            readyEntity,
            Void.class);
    ResponseEntity<ApplicationResponse> readDuringLag =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers),
            ApplicationResponse.class);
    ResponseEntity<Void> repeated =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
            HttpMethod.PATCH,
            readyEntity,
            Void.class);

    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(readDuringLag.getBody()).isNotNull();
    assertThat(readDuringLag.getBody().getAutoGranted())
        .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL);
    assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(2);

    processor.start().join();
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              ResponseEntity<ApplicationResponse> currentRead =
                  restTemplate.exchange(
                      "/api/v0/applications/" + applicationId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers),
                      ApplicationResponse.class);
              assertThat(currentRead.getBody()).isNotNull();
              assertThat(currentRead.getBody().getAutoGranted())
                  .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL);
              assertThat(currentRead.getBody().getVersion()).isEqualTo(1L);
            });
  }

  @Test
  void givenProjectionLagAfterDecision_whenDeliveryIsRepeated_thenConflictDoesNotAppendAnEvent() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest createRequest =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    HttpHeaders headers = headers();
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/applications", new HttpEntity<>(createRequest, headers), Void.class)
                .getStatusCode())
        .isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    awaitApplicationProjection(applicationId, headers);
    ApplicationResponse created =
        restTemplate
            .exchange(
                "/api/v0/applications/" + applicationId,
                HttpMethod.GET,
                new HttpEntity<>(headers),
                ApplicationResponse.class)
            .getBody();
    assertThat(created).isNotNull();
    UUID proceedingId = created.getProceedings().getFirst().getProceedingId();

    assertThat(
            restTemplate
                .exchange(
                    "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
                    HttpMethod.PATCH,
                    new HttpEntity<>(new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), headers),
                    Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              ResponseEntity<ApplicationResponse> currentRead =
                  restTemplate.exchange(
                      "/api/v0/applications/" + applicationId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers),
                      ApplicationResponse.class);
              assertThat(currentRead.getBody()).isNotNull();
              assertThat(currentRead.getBody().getAutoGranted())
                  .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL);
              assertThat(currentRead.getBody().getVersion()).isEqualTo(1L);
            });

    StreamingEventProcessor processor =
        axonConfiguration
            .getComponents(StreamingEventProcessor.class)
            .get("application-projection");
    processor.shutdown().join();
    assertThat(
            restTemplate
                .exchange(
                    "/api/v0/work-list/" + applicationId + "/assign",
                    HttpMethod.POST,
                    new HttpEntity<>(new WorkListAssignRequest(0L), headers),
                    Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    MakeDecisionRequest decisionRequest =
        MakeDecisionRequest.builder()
            .applicationVersion(1L)
            .overallDecision(DecisionStatus.GRANTED)
            .certificate(
                Map.of(
                    "certificateNumber", "AUTO-2099",
                    "issueDate", "2026-08-04",
                    "validUntil", "2027-08-04"))
            .eventHistory(
                EventHistoryRequest.builder().eventDescription("Decision recorded").build())
            .proceedings(
                List.of(
                    MakeDecisionProceedingRequest.builder()
                        .proceedingId(proceedingId)
                        .meritsDecision(
                            MeritsDecisionDetailsRequest.builder()
                                .decision(MeritsDecisionStatus.GRANTED)
                                .justification("Passed automatic assessment")
                                .build())
                        .build()))
            .build();
    HttpEntity<MakeDecisionRequest> decisionEntity = new HttpEntity<>(decisionRequest, headers);

    ResponseEntity<Void> first =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/decision",
            HttpMethod.PATCH,
            decisionEntity,
            Void.class);
    ResponseEntity<ApplicationResponse> readDuringLag =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers),
            ApplicationResponse.class);
    ResponseEntity<Void> repeated =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId + "/decision",
            HttpMethod.PATCH,
            decisionEntity,
            Void.class);

    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(readDuringLag.getBody()).isNotNull();
    assertThat(readDuringLag.getBody().getAutoGranted())
        .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL);
    assertThat(repeated.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(4);

    processor.start().join();
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              ResponseEntity<ApplicationResponse> currentRead =
                  restTemplate.exchange(
                      "/api/v0/applications/" + applicationId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers),
                      ApplicationResponse.class);
              assertThat(currentRead.getBody()).isNotNull();
              assertThat(currentRead.getBody().getAutoGranted())
                  .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL);
              assertThat(currentRead.getBody().getVersion()).isEqualTo(2L);
            });
  }

  private void awaitApplicationProjection(UUID applicationId, HttpHeaders headers) {
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(
                        restTemplate.exchange(
                            "/api/v0/applications/" + applicationId,
                            HttpMethod.GET,
                            new HttpEntity<>(headers),
                            String.class))
                    .extracting(ResponseEntity::getStatusCode)
                    .isEqualTo(HttpStatus.OK));
  }

  private HttpHeaders headers() {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);
    return headers;
  }
}
