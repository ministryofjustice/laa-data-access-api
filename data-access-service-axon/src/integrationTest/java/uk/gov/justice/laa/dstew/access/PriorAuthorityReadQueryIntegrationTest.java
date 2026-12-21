package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.AutoGrantedOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.CreatePriorAuthorityDraftRequest;
import uk.gov.justice.laa.dstew.access.model.DecisionStatus;
import uk.gov.justice.laa.dstew.access.model.DisbursementDetails;
import uk.gov.justice.laa.dstew.access.model.EventHistoryRequest;
import uk.gov.justice.laa.dstew.access.model.MakePriorAuthorityDecisionRequest;
import uk.gov.justice.laa.dstew.access.model.PriorAuthorityType;
import uk.gov.justice.laa.dstew.access.model.SavePriorAuthorityDraftResponse;
import uk.gov.justice.laa.dstew.access.model.WorkListAssignRequest;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadModel;
import uk.gov.justice.laa.dstew.access.query.readmodel.PriorAuthorityReadQuery;
import uk.gov.justice.laa.dstew.access.query.readmodel.PriorAuthorityReadTable;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;
import uk.gov.justice.laa.dstew.access.testutils.SubmittedApplicationFixture;

/** Integration tests for {@link PriorAuthorityReadTable} and {@link PriorAuthorityReadQuery}. */
class PriorAuthorityReadQueryIntegrationTest extends BaseIntegrationTest {

  private static final OffsetDateTime DATE_GRANTED =
      OffsetDateTime.of(2026, 11, 1, 10, 0, 0, 0, ZoneOffset.UTC);

  @Autowired private PriorAuthorityReadQuery readQuery;
  @Autowired private AxonConfiguration axonConfiguration;

  @Test
  void givenEmptyApplicationIds_whenQueried_thenReturnsEmptyList() {
    assertThat(readQuery.findByApplicationIds(List.of())).isEmpty();
  }

  @Test
  void givenPriorAuthorityLifecycle_whenQueried_thenReadTableTracksEveryTransition() {
    UUID applicationId = grantedApplication();
    UUID otherApplicationId = grantedApplication();

    UUID draftId = createDisbursementDraft(applicationId);
    awaitRowAtLatestSequence(draftId);

    assertThat(readQuery.findByApplicationIds(List.of(applicationId)))
        .singleElement()
        .satisfies(
            row -> {
              assertThat(row.getPriorAuthorityId()).isEqualTo(draftId);
              assertThat(row.getApplicationId()).isEqualTo(applicationId);
              assertThat(row.getPriorAuthorityType()).isEqualTo("DISBURSEMENT");
              assertThat(row.getOfficeCode()).isEqualTo("1A001B");
              assertThat(row.getStatus()).isEqualTo("DRAFT");
              assertThat(row.getDecision()).isNull();
              assertThat(row.getCaseworkerId()).isNull();
              assertThat(row.getAssignmentVersion()).isZero();
              assertThat(row.getDataVersion()).isZero();
              assertThat(row.getCreatedAt()).isNotNull();
              assertThat(row.getModifiedAt()).isNotNull();
            });

    UUID lifecycleId = createDisbursementDraft(applicationId);
    submitDraft(lifecycleId);
    awaitRowAtLatestSequence(lifecycleId);

    assertThat(readQuery.findByApplicationIds(List.of(applicationId)))
        .extracting(
            PriorAuthorityReadModel::getPriorAuthorityId, PriorAuthorityReadModel::getStatus)
        .containsExactly(
            org.assertj.core.api.Assertions.tuple(draftId, "DRAFT"),
            org.assertj.core.api.Assertions.tuple(lifecycleId, "SUBMITTED"));

    assignWorkItem(lifecycleId, 0L);
    awaitRowAtLatestSequence(lifecycleId);

    PriorAuthorityReadModel assigned =
        readQuery.findByApplicationIds(List.of(applicationId)).stream()
            .filter(row -> row.getPriorAuthorityId().equals(lifecycleId))
            .findFirst()
            .orElseThrow();
    assertThat(assigned.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID);
    assertThat(assigned.getAssignmentVersion()).isEqualTo(1L);

    decide(lifecycleId, DecisionStatus.GRANTED, BigDecimal.valueOf(150));
    awaitRowAtLatestSequence(lifecycleId);

    PriorAuthorityReadModel decided =
        readQuery.findByApplicationIds(List.of(applicationId)).stream()
            .filter(row -> row.getPriorAuthorityId().equals(lifecycleId))
            .findFirst()
            .orElseThrow();
    assertThat(decided.getStatus()).isEqualTo("DECIDED");
    assertThat(decided.getDecision()).isEqualTo("GRANTED");
    assertThat(decided.getDataVersion()).isEqualTo(1L);

    UUID otherPaId = createDisbursementDraft(otherApplicationId);
    awaitRowAtLatestSequence(otherPaId);

    assertThat(readQuery.findByApplicationIds(List.of(applicationId, otherApplicationId)))
        .extracting(PriorAuthorityReadModel::getPriorAuthorityId)
        .containsExactly(draftId, lifecycleId, otherPaId);
  }

  @Test
  void givenTableReset_whenReplayed_thenRowsAreRebuiltIdentically() throws Exception {
    UUID applicationId = grantedApplication();
    UUID draftId = createDisbursementDraft(applicationId);
    UUID decidedId = createDisbursementDraft(applicationId);
    submitDraft(decidedId);
    assignWorkItem(decidedId, 0L);
    decide(decidedId, DecisionStatus.GRANTED, BigDecimal.valueOf(150));

    awaitRowAtLatestSequence(draftId);
    awaitRowAtLatestSequence(decidedId);
    List<Map<String, Object>> before = snapshot(List.of(draftId, decidedId));

    StreamingEventProcessor processor = processor();
    processor.shutdown().get(30, TimeUnit.SECONDS);
    processor.resetTokens().get(30, TimeUnit.SECONDS);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM data_access_read_model.prior_authority", Long.class))
        .isZero();

    processor.start().get(30, TimeUnit.SECONDS);
    await()
        .atMost(30, TimeUnit.SECONDS)
        .untilAsserted(() -> assertThat(snapshot(List.of(draftId, decidedId))).isEqualTo(before));
  }

  @Test
  void givenRowAheadOfEvent_whenOlderEventHandled_thenRowIsNotOverwritten() {
    UUID applicationId = grantedApplication();
    UUID priorAuthorityId = createDisbursementDraft(applicationId);
    submitDraft(priorAuthorityId);
    awaitRowAtLatestSequence(priorAuthorityId);

    jdbcTemplate.update(
        "UPDATE data_access_read_model.prior_authority SET status = 'GUARD', version = version +"
            + " 1000 WHERE prior_authority_id = ?",
        priorAuthorityId);

    assignWorkItem(priorAuthorityId, 0L);
    awaitProcessedTo(lastGlobalIndex(priorAuthorityId));

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT status FROM data_access_read_model.prior_authority"
                    + " WHERE prior_authority_id = ?",
                String.class,
                priorAuthorityId))
        .isEqualTo("GUARD");
  }

  private UUID grantedApplication() {
    UUID applicationId = UUID.randomUUID();
    SubmittedApplicationFixture.create(
        restTemplate,
        "http://localhost:" + port,
        headers(),
        validCreateApplicationRequest(applicationId, UUID.randomUUID()));
    assertThat(
            restTemplate
                .exchange(
                    url("/api/v0/applications/" + applicationId + "/auto-grant-outcome"),
                    HttpMethod.PATCH,
                    new HttpEntity<>(
                        new AutoGrantedOutcomeRequest(
                            AutoGrantOutcome.AUTOGRANTED,
                            Map.of("certificateNumber", "PA-CERT-001")),
                        headers()),
                    Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    return applicationId;
  }

  private UUID createDisbursementDraft(UUID applicationId) {
    CreatePriorAuthorityDraftRequest request =
        CreatePriorAuthorityDraftRequest.builder()
            .applicationId(applicationId)
            .priorAuthorityType(PriorAuthorityType.DISBURSEMENT)
            .justification("Interpreter costs")
            .disbursementDetails(
                DisbursementDetails.builder()
                    .disbursementPurpose("Court interpreter")
                    .disbursementAmount(BigDecimal.valueOf(150))
                    .build())
            .build();
    var response =
        restTemplate.postForEntity(
            url("/api/v0/prior-authorities"),
            new HttpEntity<>(request, headers()),
            SavePriorAuthorityDraftResponse.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    return Objects.requireNonNull(response.getBody()).getPriorAuthorityId();
  }

  private void submitDraft(UUID priorAuthorityId) {
    var response =
        restTemplate.postForEntity(
            url("/api/v0/prior-authorities/" + priorAuthorityId + "/submit"),
            new HttpEntity<>(null, headers()),
            String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
  }

  private void assignWorkItem(UUID priorAuthorityId, long expectedVersion) {
    var response =
        restTemplate.exchange(
            url("/api/v0/work-list/" + priorAuthorityId + "/assign"),
            HttpMethod.POST,
            new HttpEntity<>(new WorkListAssignRequest(expectedVersion), headers()),
            Void.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
  }

  private void decide(UUID priorAuthorityId, DecisionStatus decision, BigDecimal amountGranted) {
    var request =
        new MakePriorAuthorityDecisionRequest()
            .decision(decision)
            .decisionJustification("Granted")
            .amountGranted(amountGranted)
            .dateGranted(DATE_GRANTED)
            .eventHistory(new EventHistoryRequest())
            .priorAuthorityVersion(0L);
    var response =
        restTemplate.exchange(
            url("/api/v0/prior-authorities/" + priorAuthorityId + "/decision"),
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
  }

  private void awaitRowAtLatestSequence(UUID priorAuthorityId) {
    long expected = lastSequence(priorAuthorityId);
    await()
        .atMost(15, TimeUnit.SECONDS)
        .pollInterval(100, TimeUnit.MILLISECONDS)
        .untilAsserted(
            () ->
                assertThat(
                        jdbcTemplate.queryForList(
                            "SELECT version FROM data_access_read_model.prior_authority"
                                + " WHERE prior_authority_id = ?",
                            Long.class,
                            priorAuthorityId))
                    .containsExactly(expected));
  }

  private List<Map<String, Object>> snapshot(List<UUID> priorAuthorityIds) {
    return priorAuthorityIds.stream()
        .flatMap(
            id ->
                jdbcTemplate
                    .queryForList(
                        "SELECT * FROM data_access_read_model.prior_authority"
                            + " WHERE prior_authority_id = ?",
                        id)
                    .stream())
        .toList();
  }

  private long lastSequence(UUID aggregateId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT max(sequence_number) FROM axon.domain_event_entry"
                + " WHERE aggregate_identifier = ?",
            Long.class,
            aggregateId.toString()));
  }

  private long lastGlobalIndex(UUID aggregateId) {
    return Objects.requireNonNull(
        jdbcTemplate.queryForObject(
            "SELECT max(global_index) FROM axon.domain_event_entry"
                + " WHERE aggregate_identifier = ?",
            Long.class,
            aggregateId.toString()));
  }

  private void awaitProcessedTo(long globalIndex) {
    await()
        .atMost(15, TimeUnit.SECONDS)
        .until(
            () ->
                processor().processingStatus().values().stream()
                    .allMatch(status -> status.getCurrentPosition().orElse(-1) >= globalIndex));
  }

  private StreamingEventProcessor processor() {
    return axonConfiguration
        .getComponents(StreamingEventProcessor.class)
        .get(PriorAuthorityReadTable.PROCESSING_GROUP);
  }
}
