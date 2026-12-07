package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import jakarta.annotation.PostConstruct;
import java.io.IOException;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.axonframework.eventsourcing.eventstore.EventStorageEngine;
import org.axonframework.eventsourcing.eventstore.jpa.AggregateBasedJpaEventStorageEngine;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Import;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.core.env.Environment;
import org.springframework.core.io.Resource;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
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
import tools.jackson.databind.ObjectMapper;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadCommand;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.eventcontent.EventContentStore;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationHistoryResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationProceedingResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationResponse;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.model.ApplicationUpdateRequest;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.AutoGranted;
import uk.gov.justice.laa.dstew.access.model.AutoGrantedOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.BillingType;
import uk.gov.justice.laa.dstew.access.model.CreateNoteRequest;
import uk.gov.justice.laa.dstew.access.model.CreatePriorAuthorityDraftRequest;
import uk.gov.justice.laa.dstew.access.model.DecisionStatus;
import uk.gov.justice.laa.dstew.access.model.DecisionStatusResponse;
import uk.gov.justice.laa.dstew.access.model.DomainEventType;
import uk.gov.justice.laa.dstew.access.model.EventHistoryRequest;
import uk.gov.justice.laa.dstew.access.model.ExpertCosts;
import uk.gov.justice.laa.dstew.access.model.ExpertDetails;
import uk.gov.justice.laa.dstew.access.model.InvolvedChildResponse;
import uk.gov.justice.laa.dstew.access.model.MakeDecisionProceedingRequest;
import uk.gov.justice.laa.dstew.access.model.MakeDecisionRequest;
import uk.gov.justice.laa.dstew.access.model.ManualOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionDetailsRequest;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionStatus;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionStatusResponse;
import uk.gov.justice.laa.dstew.access.model.OpponentResponse;
import uk.gov.justice.laa.dstew.access.model.PriorAuthorityEventType;
import uk.gov.justice.laa.dstew.access.model.PriorAuthorityHistoryGroup;
import uk.gov.justice.laa.dstew.access.model.PriorAuthorityType;
import uk.gov.justice.laa.dstew.access.model.ProviderResponse;
import uk.gov.justice.laa.dstew.access.model.ScopeLimitationResponse;
import uk.gov.justice.laa.dstew.access.model.WorkListAssignRequest;
import uk.gov.justice.laa.dstew.access.model.WorkListAssignResponse;
import uk.gov.justice.laa.dstew.access.model.WorkListUnassignRequest;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryEventResult;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryResult;
import uk.gov.justice.laa.dstew.access.query.application.history.FindApplicationHistoryQuery;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;
import uk.gov.justice.laa.dstew.access.testutils.SubmittedApplicationFixture;
import uk.gov.justice.laa.dstew.access.util.PayloadFingerprint;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;
import util.ProjectionAwaiter;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"feature.enable-dev-token=true"})
@AutoConfigureTestRestTemplate
@Import(TestJwtDecoderConfig.class)
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class PostgresAxonIntegrationTest {

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @LocalServerPort private int port;

  @Autowired private TestRestTemplate restTemplate;

  @Autowired private ObjectMapper objectMapper;

  @Autowired private EventStorageEngine eventStorageEngine;

  @Autowired private JdbcTemplate jdbcTemplate;

  @Autowired private EventContentStore eventContentStore;

  @Autowired private CommandGateway commandGateway;

  @Autowired private QueryGateway queryGateway;

  @Autowired private Environment environment;

  private ProjectionAwaiter projectionAwaiter;

  @PostConstruct
  void initialiseProjectionAwaiter() {
    projectionAwaiter = new ProjectionAwaiter(queryGateway);
  }

  @Test
  void givenPostgresAxonStore_whenHealthRequested_thenReportsUp() {
    ResponseEntity<String> response =
        restTemplate.getForEntity("http://localhost:" + port + "/actuator/health", String.class);

    List<String> axonTables =
        jdbcTemplate.queryForList(
            """
            SELECT table_name
            FROM information_schema.tables
            WHERE table_schema = 'axon'
              AND table_name IN (
                'domain_event_entry',
                'token_entry'
              )
            ORDER BY table_name
            """,
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).contains("\"status\":\"UP\"");
    assertThat(
            environment.getProperty("spring.main.allow-circular-references", Boolean.class, false))
        .isFalse();
    assertThat(eventStorageEngine.getClass().getSimpleName())
        .isEqualTo("ContentSeparatingStorageEngine");
    assertThat(eventStorageEngine)
        .extracting("delegate")
        .isInstanceOf(AggregateBasedJpaEventStorageEngine.class);
    assertThat(axonTables).containsExactly("domain_event_entry", "token_entry");
  }

  @Test
  void
      givenApplicationDraft_whenDocumentUploadedAndSubmitted_thenPreservesDocumentAndRejectsFurtherUploads() {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T15:10:27.430Z");
    createDocumentDraft(applicationId);

    commandGateway.sendAndWait(
        new ApplicationDocumentUploadCommand(
            applicationId,
            documentId,
            "GATEWAY_EVIDENCE",
            uploadedAt,
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            "originalFilename.pdf"));

    List<Map<String, Object>> events =
        jdbcTemplate.queryForList(
            "SELECT e.aggregate_identifier, e.payload_type, e.sequence_number, "
                + "convert_from(e.payload, 'UTF8') AS payload, c.content::text AS content "
                + "FROM axon.domain_event_entry e "
                + "LEFT JOIN axon.event_content c ON c.event_id = e.event_identifier "
                + "WHERE e.aggregate_identifier = ? ORDER BY e.sequence_number",
            applicationId.toString());

    assertThat(events)
        .hasSize(2)
        .element(1)
        .satisfies(
            event -> {
              assertThat(event.get("aggregate_identifier")).isEqualTo(applicationId.toString());
              assertThat(event.get("payload_type")).isEqualTo("access.ApplicationDocumentUploaded");
              assertThat(event.get("sequence_number")).isEqualTo(1L);
              assertThat(event.get("payload").toString())
                  .doesNotContain("originalFilename.pdf", "originalFilename", "fileName")
                  .doesNotContain("fileSuffix");
              var content = objectMapper.readTree(event.get("content").toString());
              assertThat(content.get("fileSuffix").asString()).isEqualTo(".pdf");
              assertThat(content.get("originalFilename").asString())
                  .isEqualTo("originalFilename.pdf");
            });

    assertThat(uploadedFilenames(applicationId, documentId))
        .containsExactly("originalFilename.pdf");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isZero();
    commandGateway.sendAndWait(new SubmitApplicationDraftCommand(applicationId, Instant.now()));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT payload -> 'documentFilenames' ->> ? FROM axon.application_data "
                    + "WHERE application_id = ? AND version = 0",
                String.class,
                documentId.toString(),
                applicationId))
        .isEqualTo("originalFilename.pdf");
    await()
        .atMost(10, TimeUnit.SECONDS)
        .untilAsserted(
            () -> {
              ApplicationResponse application = awaitGetApplication(applicationId).getBody();
              assertThat(application.getUploadedDocuments())
                  .singleElement()
                  .satisfies(
                      document -> {
                        assertThat(document.getDocumentId()).isEqualTo(documentId);
                        assertThat(document.getFileName()).isEqualTo("originalFilename.pdf");
                        assertThat(document.getDocumentType())
                            .isEqualTo(
                                uk.gov.justice.laa.dstew.access.model.DocumentType
                                    .GATEWAY_EVIDENCE);
                        assertThat(document.getChecksum()).isEqualTo("checksum");
                      });
              assertThat(application.getVersion()).isZero();
            });
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT uploaded_documents::text FROM axon.application_current_state WHERE application_id = ?",
                String.class,
                applicationId))
        .contains(documentId.toString())
        .contains("fileSuffix", ".pdf")
        .doesNotContain("originalFilename.pdf", "fileName");
    assertThatThrownBy(
            () ->
                commandGateway.sendAndWait(
                    new ApplicationDocumentUploadCommand(
                        applicationId,
                        UUID.randomUUID(),
                        "GATEWAY_EVIDENCE",
                        Instant.now(),
                        12L,
                        "application/pdf",
                        "checksum",
                        "CIVIL_APPLY",
                        "another.pdf")))
        .isInstanceOfSatisfying(
            ValidationException.class,
            failure ->
                assertThat(failure.errors())
                    .contains("Documents can only be uploaded to an application draft"));
  }

  @Test
  void givenDocumentEventAppendFails_whenUploaded_thenFilenameContentRollsBack() {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    createDocumentDraft(applicationId);
    ApplicationDocumentUploadCommand command =
        new ApplicationDocumentUploadCommand(
            applicationId,
            documentId,
            "GATEWAY_EVIDENCE",
            Instant.now(),
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            "client-report.pdf");
    jdbcTemplate.execute(
        """
                CREATE OR REPLACE FUNCTION axon.reject_test_document_upload()
                RETURNS trigger AS $$
                BEGIN
                    IF NEW.aggregate_identifier = '%s' AND NEW.sequence_number = 1 THEN
                        RAISE EXCEPTION 'forced document event append failure';
                    END IF;
                    RETURN NEW;
                END;
                $$ LANGUAGE plpgsql
                """
            .formatted(applicationId));
    jdbcTemplate.execute(
        """
                CREATE TRIGGER reject_test_document_upload
                BEFORE INSERT ON axon.domain_event_entry
                FOR EACH ROW EXECUTE FUNCTION axon.reject_test_document_upload()
                """);
    try {
      assertThatThrownBy(() -> commandGateway.sendAndWait(command))
          .hasStackTraceContaining("forced document event append failure");
    } finally {
      jdbcTemplate.execute(
          "DROP TRIGGER IF EXISTS reject_test_document_upload ON axon.domain_event_entry");
      jdbcTemplate.execute("DROP FUNCTION IF EXISTS axon.reject_test_document_upload()");
    }

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isZero();
    assertThat(uploadedFilenames(applicationId, documentId)).isEmpty();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(1);

    commandGateway.sendAndWait(command);
    assertThat(uploadedFilenames(applicationId, documentId)).containsExactly("client-report.pdf");
  }

  private List<String> uploadedFilenames(UUID applicationId, UUID documentId) {
    return jdbcTemplate.queryForList(
        "SELECT c.content ->> 'originalFilename' FROM axon.domain_event_entry e"
            + " JOIN axon.event_content c ON c.event_id = e.event_identifier"
            + " WHERE e.aggregate_identifier = ?"
            + " AND e.payload_type = 'access.ApplicationDocumentUploaded'"
            + " AND convert_from(e.payload, 'UTF8')::jsonb ->> 'documentId' = ?",
        String.class,
        applicationId.toString(),
        documentId.toString());
  }

  @Test
  void givenUploadedDocument_whenContentErased_thenRowIsKeptAndAggregateStillLoads() {
    UUID applicationId = UUID.randomUUID();
    createDocumentDraft(applicationId);
    commandGateway.sendAndWait(uploadCommand(applicationId, "client-report.pdf"));
    String eventId = uploadedEventIds(applicationId).getFirst();

    eventContentStore.erase(List.of(eventId));

    Map<String, Object> erased = contentRow(eventId);
    assertThat(erased.get("content")).isEqualTo("{}");
    assertThat(erased.get("erased_at")).isNotNull();
    eventContentStore.erase(List.of(eventId));
    assertThat(contentRow(eventId)).isEqualTo(erased);

    commandGateway.sendAndWait(uploadCommand(applicationId, "another.pdf"));
    assertThat(uploadedEventIds(applicationId)).hasSize(2);
  }

  @Test
  void givenEventContentRow_whenChangedOtherThanByErasure_thenRejected() {
    UUID applicationId = UUID.randomUUID();
    createDocumentDraft(applicationId);
    commandGateway.sendAndWait(uploadCommand(applicationId, "client-report.pdf"));
    commandGateway.sendAndWait(uploadCommand(applicationId, "another.pdf"));
    List<String> eventIds = uploadedEventIds(applicationId);
    String eventId = eventIds.getFirst();

    assertThat(
            List.of(
                "DELETE FROM axon.event_content WHERE event_id = ?",
                "UPDATE axon.event_content SET content = '{}'::jsonb WHERE event_id = ?",
                "UPDATE axon.event_content SET content = '{}'::jsonb, erased_at = now(),"
                    + " created_at = now() - interval '1 day' WHERE event_id = ?"))
        .allSatisfy(
            statement ->
                assertThatThrownBy(() -> jdbcTemplate.update(statement, eventId))
                    .hasStackTraceContaining("Event content is immutable except for erasure"));

    eventContentStore.erase(List.of(eventId));
    assertThat(
            List.of(
                "DELETE FROM axon.event_content WHERE event_id = ?",
                "UPDATE axon.event_content SET content = '{}'::jsonb, erased_at = now()"
                    + " WHERE event_id = ?",
                "UPDATE axon.event_content SET erased_at = NULL WHERE event_id = ?"))
        .allSatisfy(
            statement ->
                assertThatThrownBy(() -> jdbcTemplate.update(statement, eventId))
                    .hasStackTraceContaining("Event content is immutable except for erasure"));
    assertThat(contentRow(eventIds.get(1)).get("erased_at")).isNull();
  }

  @Test
  void givenMigratedDatabase_whenEventContentInspected_thenItHasNoTags() {
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT column_name FROM information_schema.columns"
                    + " WHERE table_schema = 'axon' AND table_name = 'event_content'",
                String.class))
        .containsExactlyInAnyOrder("event_id", "content", "created_at", "erased_at");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT indexname FROM pg_indexes"
                    + " WHERE schemaname = 'axon' AND tablename = 'event_content'",
                String.class))
        .doesNotContain("event_content_tags_idx");
  }

  @Test
  void givenContentRowLost_whenAggregateSourced_thenFailsInsteadOfLoadingAsErased() {
    UUID applicationId = UUID.randomUUID();
    createDocumentDraft(applicationId);
    commandGateway.sendAndWait(uploadCommand(applicationId, "client-report.pdf"));
    String eventId = uploadedEventIds(applicationId).getFirst();
    Map<String, Object> row =
        jdbcTemplate.queryForMap(
            "SELECT content::text AS content FROM axon.event_content WHERE event_id = ?", eventId);
    // Rows cannot be deleted, so bypass the guard to simulate a lost row.
    jdbcTemplate.execute(
        "ALTER TABLE axon.event_content DISABLE TRIGGER event_content_immutable;"
            + " DELETE FROM axon.event_content WHERE event_id = '%s';".formatted(eventId)
            + " ALTER TABLE axon.event_content ENABLE TRIGGER event_content_immutable");
    try {
      assertThatThrownBy(
              () -> commandGateway.sendAndWait(uploadCommand(applicationId, "another.pdf")))
          .hasStackTraceContaining(
              "Event "
                  + eventId
                  + " of type access.ApplicationDocumentUploaded has no content row");
    } finally {
      // Restore the row so event processors that read content are not left stuck.
      jdbcTemplate.update(
          "INSERT INTO axon.event_content (event_id, content) VALUES (?, ?::jsonb)",
          eventId,
          row.get("content"));
    }
    assertThat(uploadedEventIds(applicationId)).hasSize(1);
  }

  private ApplicationDocumentUploadCommand uploadCommand(UUID applicationId, String filename) {
    return new ApplicationDocumentUploadCommand(
        applicationId,
        UUID.randomUUID(),
        "GATEWAY_EVIDENCE",
        Instant.now(),
        12L,
        "application/pdf",
        "checksum",
        "CIVIL_APPLY",
        filename);
  }

  private List<String> uploadedEventIds(UUID applicationId) {
    return jdbcTemplate.queryForList(
        "SELECT event_identifier FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
            + " AND payload_type = 'access.ApplicationDocumentUploaded' ORDER BY sequence_number",
        String.class,
        applicationId.toString());
  }

  private Map<String, Object> contentRow(String eventId) {
    return jdbcTemplate.queryForMap(
        "SELECT content::text AS content, erased_at FROM axon.event_content WHERE event_id = ?",
        eventId);
  }

  private void createDocumentDraft(UUID applicationId) {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    commandGateway.sendAndWait(
        new CreateApplicationDraftCommand(
            applicationId,
            "APPLICATION_SUBMITTED",
            request.getLaaReference(),
            request.getApplicationContent(),
            PayloadFingerprint.compute(objectMapper.writeValueAsString(request)),
            1,
            "BaseCivilApplication.json",
            Instant.now(),
            request.getPotentialDuplicates()));
  }

  @Test
  void givenFreshDatabase_whenFlywayRuns_thenCreatesOnlyTheCurrentSchema() throws IOException {
    List<String> appliedVersions =
        jdbcTemplate.queryForList(
            """
            SELECT version
            FROM axon.flyway_schema_history
            WHERE success
              AND version IS NOT NULL
            ORDER BY installed_rank
            """,
            String.class);
    List<String> tables =
        jdbcTemplate.queryForList(
            """
            SELECT table_name
            FROM information_schema.tables
            WHERE table_schema = 'axon'
            ORDER BY table_name
            """,
            String.class);
    List<String> sequences =
        jdbcTemplate.queryForList(
            """
            SELECT sequence_name
            FROM information_schema.sequences
            WHERE sequence_schema = 'axon'
            ORDER BY sequence_name
            """,
            String.class);

    assertThat(appliedVersions).containsExactlyElementsOf(expectedMigrationVersions());
    assertThat(tables)
        .containsExactly(
            "application_current_state",
            "application_data",
            "application_group_route",
            "application_list_index",
            "domain_event_entry",
            "event_content",
            "flyway_schema_history",
            "lifecycle_stream",
            "linked_application_group_current_state",
            "linked_group_justification",
            "prior_authority_current_state",
            "prior_authority_data",
            "token_entry",
            "work_item_route",
            "work_list_group_member",
            "work_list_item");
    assertThat(sequences)
        .containsExactly("aggregate-event-global-index-sequence", "lifecycle_stream_id_seq");
    assertThat(
            jdbcTemplate.queryForObject(
                """
            SELECT is_nullable
            FROM information_schema.columns
            WHERE table_schema = 'axon'
              AND table_name = 'token_entry'
              AND column_name = 'mask'
            """,
                String.class))
        .isEqualTo("NO");
  }

  @Test
  void givenApplicationData_whenMutated_thenOnlyControlledRetentionDeleteIsAllowed() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ? AND version = 0",
                Integer.class,
                applicationId))
        .isEqualTo(1);

    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "UPDATE axon.application_data SET payload = '{}'::jsonb WHERE application_id = ?",
                    applicationId))
        .hasStackTraceContaining("application_data is append-only; UPDATE is prohibited");
    assertThatThrownBy(
            () ->
                jdbcTemplate.update(
                    "DELETE FROM axon.application_data WHERE application_id = ?", applicationId))
        .hasStackTraceContaining("application_data is append-only; DELETE is prohibited");

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT axon.delete_application_data_for_retention(?)", Long.class, applicationId))
        .isEqualTo(1L);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_current_state WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isEqualTo(1);

    ResponseEntity<String> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            String.class);
    // Detail content comes from the event content store, not application_data.
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);

    List<String> currentStateColumns =
        jdbcTemplate.queryForList(
            "SELECT column_name FROM information_schema.columns "
                + "WHERE table_schema = 'axon' AND table_name = 'application_current_state'",
            String.class);
    assertThat(currentStateColumns)
        .contains("application_data_version")
        .doesNotContain("laa_reference", "application_content", "individuals", "proceedings");
  }

  @Test
  void givenValidDraft_whenSubmitted_thenPersistsEventAndCurrentStateProjection() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);

    UUID createdApplicationId =
        createSubmitted(validCreateApplicationRequest(applicationId, applyProceedingId), headers);
    assertThat(createdApplicationId).isEqualTo(applicationId);

    ApplicationReadModel projected = projectionAwaiter.awaitApplication(createdApplicationId);
    assertThat(projected.getApplicationId()).isEqualTo(createdApplicationId);
    assertThat(projected.getStatus()).isEqualTo("APPLICATION_SUBMITTED");
    assertThat(projected.getLaaReference()).isEqualTo("LAA-123");
    assertThat(projected.getSchemaVersion()).isEqualTo(1);
    assertThat(projected.getSubmittedAt()).isEqualTo(projected.getModifiedAt());
    assertThat(projected.getSubmittedAt()).isNotEqualTo(Instant.parse("2026-07-14T12:30:00Z"));
    assertThat(projected.getOfficeCode()).isEqualTo("1A001B");
    assertThat(projected.getUsedDelegatedFunctions()).isFalse();
    assertThat(projected.getCategoryOfLaw()).isEqualTo("Family");
    assertThat(projected.getMatterType()).isEqualTo("special children act (SCA)");
    assertThat(projected.getCreatedAt()).isNotNull().isBeforeOrEqualTo(projected.getModifiedAt());
    assertThat(projected.getProvider()).isNotNull();
    assertThat(projected.getProvider().getOfficeCode()).isEqualTo("1A001B");
    assertThat(projected.getProceedings())
        .singleElement()
        .satisfies(
            proceeding -> {
              assertThat(proceeding.getId()).isEqualTo(applyProceedingId);
              assertThat(proceeding.getDescription()).isEqualTo("Care order");
              assertThat(proceeding.getLeadProceeding()).isTrue();
            });

    assertThat(awaitHistory(createdApplicationId, 1))
        .singleElement()
        .satisfies(
            history -> {
              assertThat(history.eventType()).isEqualTo("APPLICATION_CREATED");
              assertThat(history.serviceName()).isEqualTo("CIVIL_APPLY");
            });

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT payload ->> 'laaReference' FROM axon.application_data "
                    + "WHERE application_id = ? AND version = 0",
                String.class,
                applicationId))
        .isEqualTo("LAA-123");

    List<Map<String, Object>> events =
        jdbcTemplate.queryForList(
            "SELECT payload_type, sequence_number FROM axon.domain_event_entry "
                + "WHERE aggregate_identifier = ?",
            applicationId.toString());
    assertThat(events)
        .extracting(event -> event.get("payload_type"))
        .containsExactlyInAnyOrder("access.ApplicationDraftStarted", "access.ApplicationCreated");
  }

  @Test
  void givenSubmittedApplication_whenUpdatedWithAnyRequestStatus_thenStatusIsPreserved() {
    UUID id = UUID.randomUUID();
    ApplicationCreateRequest created = validCreateApplicationRequest(id, UUID.randomUUID());
    restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v0/applications",
        new HttpEntity<>(created, headers()),
        Void.class);
    projectionAwaiter.awaitApplication(id);
    Map<String, Object> body = new HashMap<>();
    body.put("applicationContent", created.getApplicationContent());

    long version = 0L;
    for (String value :
        Arrays.asList(
            "omitted",
            null,
            "APPLICATION_IN_PROGRESS",
            "APPLICATION_SUBMITTED",
            "APPLICATION_GRANTED",
            "APPLICATION_REFUSED")) {
      if (!"omitted".equals(value)) {
        body.put("status", value);
      }
      ResponseEntity<Void> response =
          restTemplate.exchange(
              "http://localhost:" + port + "/api/v0/applications/" + id,
              HttpMethod.PATCH,
              new HttpEntity<>(body, headers()),
              Void.class);
      assertThat(response.getStatusCode()).as("status %s", value).isEqualTo(HttpStatus.NO_CONTENT);
      var application = projectionAwaiter.awaitApplicationVersion(id, ++version);
      assertThat(application.getStatus()).as("status %s", value).isEqualTo("APPLICATION_SUBMITTED");
      assertThat(application.getDecisionStatus()).as("status %s", value).isNull();
      assertThat(application.getAutoGranted())
          .as("status %s", value)
          .isEqualTo(AutoGrantedState.PENDING);
      assertThat(application.getCertificate()).as("status %s", value).isNullOrEmpty();
    }

    projectionAwaiter.awaitApplicationVersion(id, 6L);
    assertThat(awaitGetApplication(id).getBody().getStatus())
        .isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED);

    body.put("status", "NOT_A_STATUS");
    ResponseEntity<String> invalid =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + id,
            HttpMethod.PATCH,
            new HttpEntity<>(body, headers()),
            String.class);
    assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(awaitGetApplication(id).getBody().getVersion()).isEqualTo(6L);
  }

  @Test
  void
      givenDecidedApplication_whenUpdatedWithConflictingStatus_thenDecisionAndContentRemainEditable() {
    for (DecisionStatus outcome : List.of(DecisionStatus.GRANTED, DecisionStatus.REFUSED)) {
      UUID id = UUID.randomUUID();
      ApplicationCreateRequest created = validCreateApplicationRequest(id, UUID.randomUUID());
      restTemplate.postForEntity(
          "http://localhost:" + port + "/api/v0/applications",
          new HttpEntity<>(created, headers()),
          Void.class);
      UUID proceedingId =
          projectionAwaiter.awaitApplication(id).getProceedings().getFirst().getId();
      markReadyForManualDecision(id);
      assignForManualDecision(id);
      MakeDecisionRequest decision =
          MakeDecisionRequest.builder()
              .applicationVersion(1L)
              .overallDecision(outcome)
              .certificate(
                  outcome == DecisionStatus.GRANTED ? Map.of("certificateNumber", "CERT-1") : null)
              .eventHistory(EventHistoryRequest.builder().eventDescription("Decision").build())
              .proceedings(
                  List.of(
                      MakeDecisionProceedingRequest.builder()
                          .proceedingId(proceedingId)
                          .meritsDecision(
                              MeritsDecisionDetailsRequest.builder()
                                  .decision(MeritsDecisionStatus.valueOf(outcome.name()))
                                  .justification("Decision reason")
                                  .build())
                          .build()))
              .build();
      ResponseEntity<Void> decisionResponse =
          restTemplate.exchange(
              "http://localhost:" + port + "/api/v0/applications/" + id + "/decision",
              HttpMethod.PATCH,
              new HttpEntity<>(decision, headers()),
              Void.class);
      assertThat(decisionResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
      projectionAwaiter.awaitApplicationVersion(id, 2L);

      Map<String, Object> content = new HashMap<>(created.getApplicationContent());
      Map<String, Object> client = new HashMap<>((Map<String, Object>) content.get("client"));
      client.put("firstName", "Updated");
      content.put("client", client);
      Map<String, Object> update =
          Map.of("status", "APPLICATION_SUBMITTED", "applicationContent", content);
      ResponseEntity<Void> response =
          restTemplate.exchange(
              "http://localhost:" + port + "/api/v0/applications/" + id,
              HttpMethod.PATCH,
              new HttpEntity<>(update, headers()),
              Void.class);
      assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
      var updated = projectionAwaiter.awaitApplicationVersion(id, 3L);
      assertThat(updated.getCertificate())
          .isEqualTo(
              outcome == DecisionStatus.GRANTED ? Map.of("certificateNumber", "CERT-1") : null);
      ApplicationResponse application = awaitGetApplication(id).getBody();
      assertThat(application.getStatus())
          .isEqualTo(ApplicationStatus.valueOf("APPLICATION_" + outcome.name()));
      assertThat(application.getDecisionStatus())
          .isEqualTo(DecisionStatusResponse.valueOf(outcome.name()));
      assertThat(application.getClient().getFirstName()).isEqualTo("Updated");
      assertThat(application.getProceedings().getFirst().getMeritsDecision())
          .isEqualTo(MeritsDecisionStatusResponse.valueOf(outcome.name()));
    }
  }

  @Test
  void givenInProgressStatusOnCreate_whenUpdated_thenPreservesSubmittedStatusAndPersistsData() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest submitted =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    ApplicationCreateRequest inProgress =
        submitted.toBuilder().status(ApplicationStatus.APPLICATION_IN_PROGRESS).build();
    restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v0/applications",
        new HttpEntity<>(inProgress, headers()),
        Void.class);
    projectionAwaiter.awaitApplication(applicationId);

    ApplicationUpdateRequest update =
        new ApplicationUpdateRequest()
            .status(ApplicationStatus.APPLICATION_SUBMITTED)
            .applicationContent(submitted.getApplicationContent());
    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId,
            HttpMethod.PATCH,
            new HttpEntity<>(update, headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    ApplicationReadModel projected = projectionAwaiter.awaitApplicationVersion(applicationId, 1L);
    assertThat(projected.getStatus()).isEqualTo("APPLICATION_SUBMITTED");
    assertThat(projected.getAutoGranted()).isEqualTo(AutoGrantedState.PENDING);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isEqualTo(2);
    assertThat(
            jdbcTemplate.queryForMap(
                "SELECT payload_type, convert_from(payload, 'UTF8') AS payload "
                    + "FROM axon.domain_event_entry "
                    + "WHERE aggregate_identifier = ? AND sequence_number = 1",
                applicationId.toString()))
        .satisfies(
            event -> {
              assertThat(event.get("payload_type").toString()).endsWith("ApplicationUpdated");
              assertThat(event.get("payload").toString())
                  .contains("applicationDataVersion", "APPLICATION_SUBMITTED")
                  .doesNotContain(
                      "applicationContent", "proceedings", "individuals", "LAA-123", "Ada");
            });
  }

  @Test
  void givenEventAppendFails_whenDraftSubmitted_thenImmutableDataAppendRollsBack() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest submitted =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    assertThat(post(submitted, headers()).getStatusCode()).isEqualTo(HttpStatus.CREATED);
    jdbcTemplate.execute(
        """
        CREATE OR REPLACE FUNCTION axon.reject_test_application_update()
        RETURNS trigger AS $$
        BEGIN
          IF NEW.aggregate_identifier = '%s' AND NEW.sequence_number = 1 THEN
            RAISE EXCEPTION 'forced ApplicationUpdatedEvent append failure';
          END IF;
          RETURN NEW;
        END;
        $$ LANGUAGE plpgsql
        """
            .formatted(applicationId));
    jdbcTemplate.execute(
        """
        CREATE TRIGGER reject_test_application_update
        BEFORE INSERT ON axon.domain_event_entry
        FOR EACH ROW EXECUTE FUNCTION axon.reject_test_application_update()
        """);

    ResponseEntity<String> response;
    try {
      response =
          restTemplate.postForEntity(
              "http://localhost:"
                  + port
                  + "/api/v0/application-drafts/"
                  + applicationId
                  + "/submit",
              new HttpEntity<>(headers()),
              String.class);
    } finally {
      jdbcTemplate.execute(
          "DROP TRIGGER IF EXISTS reject_test_application_update ON axon.domain_event_entry");
      jdbcTemplate.execute("DROP FUNCTION IF EXISTS axon.reject_test_application_update()");
    }

    assertThat(response.getStatusCode().is5xxServerError()).isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isZero();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(1);
    assertThat(
            restTemplate
                .exchange(
                    "http://localhost:" + port + "/api/v0/applications/" + applicationId,
                    HttpMethod.GET,
                    new HttpEntity<>(headers()),
                    String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void givenEventAppendFails_whenApplicationUpdated_thenImmutableDataAppendRollsBack() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest submitted =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    ApplicationCreateRequest inProgress =
        submitted.toBuilder().status(ApplicationStatus.APPLICATION_IN_PROGRESS).build();
    restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v0/applications",
        new HttpEntity<>(inProgress, headers()),
        Void.class);
    projectionAwaiter.awaitApplication(applicationId);
    jdbcTemplate.execute(
        """
        CREATE OR REPLACE FUNCTION axon.reject_test_application_update()
        RETURNS trigger AS $$
        BEGIN
          IF NEW.aggregate_identifier = '%s' AND NEW.sequence_number = 1 THEN
            RAISE EXCEPTION 'forced ApplicationUpdatedEvent append failure';
          END IF;
          RETURN NEW;
        END;
        $$ LANGUAGE plpgsql
        """
            .formatted(applicationId));
    jdbcTemplate.execute(
        """
        CREATE TRIGGER reject_test_application_update
        BEFORE INSERT ON axon.domain_event_entry
        FOR EACH ROW EXECUTE FUNCTION axon.reject_test_application_update()
        """);

    ResponseEntity<String> response;
    try {
      ApplicationUpdateRequest update =
          new ApplicationUpdateRequest()
              .status(ApplicationStatus.APPLICATION_SUBMITTED)
              .applicationContent(submitted.getApplicationContent());
      response =
          restTemplate.exchange(
              "http://localhost:" + port + "/api/v0/applications/" + applicationId,
              HttpMethod.PATCH,
              new HttpEntity<>(update, headers()),
              String.class);
    } finally {
      jdbcTemplate.execute(
          "DROP TRIGGER IF EXISTS reject_test_application_update ON axon.domain_event_entry");
      jdbcTemplate.execute("DROP FUNCTION IF EXISTS axon.reject_test_application_update()");
    }

    assertThat(response.getStatusCode().is5xxServerError()).isTrue();
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(1);
    assertThat(projectionAwaiter.awaitApplication(applicationId).getApplicationVersion()).isZero();
  }

  @Test
  void givenApplication_whenMakeDecision_thenAppendsSensitiveVersionAndThinEvent() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, applyProceedingId), headers());
    ApplicationReadModel created = projectionAwaiter.awaitApplication(applicationId);
    markReadyForManualDecision(applicationId);
    assignForManualDecision(applicationId);
    UUID proceedingId = created.getProceedings().getFirst().getId();

    MakeDecisionRequest request =
        MakeDecisionRequest.builder()
            .applicationVersion(1L)
            .overallDecision(DecisionStatus.REFUSED)
            .eventHistory(
                EventHistoryRequest.builder().eventDescription("Decision recorded").build())
            .proceedings(
                List.of(
                    MakeDecisionProceedingRequest.builder()
                        .proceedingId(proceedingId)
                        .meritsDecision(
                            MeritsDecisionDetailsRequest.builder()
                                .decision(MeritsDecisionStatus.REFUSED)
                                .reason("Insufficient evidence")
                                .justification("The evidence did not meet the test")
                                .build())
                        .build()))
            .build();

    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/decision",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    ApplicationReadModel decided = projectionAwaiter.awaitApplicationVersion(applicationId, 2L);
    assertThat(decided.getStatus()).isEqualTo("APPLICATION_REFUSED");
    assertThat(decided.getDecisionStatus()).isEqualTo("REFUSED");
    assertThat(decided.getAutoGranted()).isEqualTo(AutoGrantedState.MANUAL);
    assertThat(decided.getMeritsDecisions().get(proceedingId).justification())
        .isEqualTo("The evidence did not meet the test");

    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT payload ->> 'overallDecision' FROM axon.application_data "
                    + "WHERE application_id = ? AND version = 2",
                String.class,
                applicationId))
        .isEqualTo("REFUSED");
    Map<String, Object> decisionEvent =
        jdbcTemplate.queryForMap(
            "SELECT convert_from(e.payload, 'UTF8') AS payload, c.content::text AS content "
                + "FROM axon.domain_event_entry e "
                + "JOIN axon.event_content c ON c.event_id = e.event_identifier "
                + "WHERE e.aggregate_identifier = ? AND e.sequence_number = 4",
            applicationId.toString());
    assertThat(decisionEvent.get("payload").toString())
        .contains("applicationDataVersion", "REFUSED")
        .doesNotContain("Insufficient evidence", "The evidence did not meet the test");
    assertThat(
            objectMapper
                .readTree(decisionEvent.get("payload").toString())
                .get("proceedingDecisions")
                .get(proceedingId.toString())
                .asString())
        .isEqualTo("REFUSED");
    assertThat(decisionEvent.get("content").toString())
        .contains("The evidence did not meet the test");

    assertThat(
            awaitHistoryTypes(
                applicationId,
                "APPLICATION_CREATED",
                "ASSIGN_APPLICATION_TO_CASEWORKER",
                "APPLICATION_MAKE_DECISION_REFUSED"))
        .hasSize(3);
    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search?eventType=APPLICATION_MAKE_DECISION_REFUSED",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);
    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(historyResponse.getBody().getEvents())
        .singleElement()
        .satisfies(event -> assertThat(event.getEventDescription()).isEqualTo("Decision recorded"));
    ApplicationResponse application = awaitGetApplication(applicationId).getBody();
    assertThat(application.getDecisionStatus()).isEqualTo(DecisionStatusResponse.REFUSED);
    assertThat(application.getAutoGranted()).isEqualTo(AutoGranted.MANUAL);
    assertThat(application.getVersion()).isEqualTo(2L);
    assertThat(application.getProceedings().getFirst().getMeritsDecision())
        .isEqualTo(MeritsDecisionStatusResponse.REFUSED);

    ResponseEntity<Void> staleResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/decision",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);
    assertThat(staleResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isEqualTo(3);
  }

  @Test
  void givenSubmittedApplication_whenAutomaticallyGranted_thenPersistsCompleteDecision() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    UUID proceedingId =
        projectionAwaiter.awaitApplication(applicationId).getProceedings().getFirst().getId();
    var request =
        new AutoGrantedOutcomeRequest(
            AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "AUTO-2126"));

    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    ApplicationReadModel granted = projectionAwaiter.awaitApplicationVersion(applicationId, 1L);
    assertThat(granted.getStatus()).isEqualTo("APPLICATION_GRANTED");
    assertThat(granted.getAutoGranted()).isEqualTo(AutoGrantedState.AUTOGRANTED);
    assertThat(granted.getDecisionStatus()).isEqualTo("GRANTED");
    assertThat(granted.getMeritsDecisions()).containsKey(proceedingId);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT payload -> 'certificate' ->> 'certificateNumber' "
                    + "FROM axon.application_data WHERE application_id = ? AND version = 1",
                String.class,
                applicationId))
        .isEqualTo("AUTO-2126");
  }

  @Test
  void givenSubmittedApplication_whenMarkedReady_thenPersistsManualOutcomeAndThinEvent() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);
    ManualOutcomeRequest request = new ManualOutcomeRequest(AutoGrantOutcome.MANUAL);

    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    ApplicationReadModel ready = projectionAwaiter.awaitApplicationVersion(applicationId, 1L);
    assertThat(ready.getStatus()).isEqualTo("APPLICATION_SUBMITTED");
    assertThat(ready.getAutoGranted()).isEqualTo(AutoGrantedState.MANUAL);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT payload ->> 'autoGranted' FROM axon.application_data "
                    + "WHERE application_id = ? AND version = 1",
                String.class,
                applicationId))
        .isEqualTo("MANUAL");
    assertThat(
            jdbcTemplate.queryForMap(
                "SELECT payload_type, convert_from(payload, 'UTF8') AS payload "
                    + "FROM axon.domain_event_entry "
                    + "WHERE aggregate_identifier = ? AND sequence_number = 2",
                applicationId.toString()))
        .satisfies(
            event -> {
              assertThat(event.get("payload_type").toString())
                  .endsWith("ApplicationReadyForManualAssessment");
              assertThat(event.get("payload").toString())
                  .contains("applicationDataVersion")
                  .doesNotContain("applicationContent", "LAA-123");
            });
  }

  @Test
  void givenApplicationCertificate_whenGetCertificate_thenReturnsCurrentCertificate() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, applyProceedingId), headers());
    markReadyForManualDecision(applicationId);
    assignForManualDecision(applicationId);
    UUID proceedingId =
        projectionAwaiter.awaitApplication(applicationId).getProceedings().getFirst().getId();
    Map<String, Object> certificate =
        Map.of(
            "certificateNumber", "TESTCERT001",
            "issueDate", "2026-03-03",
            "validUntil", "2027-03-03");
    MakeDecisionRequest request =
        MakeDecisionRequest.builder()
            .applicationVersion(1L)
            .overallDecision(DecisionStatus.GRANTED)
            .certificate(certificate)
            .eventHistory(
                EventHistoryRequest.builder().eventDescription("Certificate granted").build())
            .proceedings(
                List.of(
                    MakeDecisionProceedingRequest.builder()
                        .proceedingId(proceedingId)
                        .meritsDecision(
                            MeritsDecisionDetailsRequest.builder()
                                .decision(MeritsDecisionStatus.GRANTED)
                                .justification("Decision approved")
                                .build())
                        .build()))
            .build();

    ResponseEntity<Void> decisionResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/decision",
            HttpMethod.PATCH,
            new HttpEntity<>(request, headers()),
            Void.class);
    assertThat(decisionResponse.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    projectionAwaiter.awaitApplicationVersion(applicationId, 2L);

    ResponseEntity<Map<String, Object>> certificateResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/certificate",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            new ParameterizedTypeReference<>() {});

    assertThat(certificateResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(certificateResponse.getBody()).containsAllEntriesOf(certificate);

    UUID applicationWithoutCertificate = UUID.randomUUID();
    createSubmitted(
        validCreateApplicationRequest(applicationWithoutCertificate, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationWithoutCertificate);
    ResponseEntity<String> missingCertificateResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationWithoutCertificate
                + "/certificate",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            String.class);
    assertThat(missingCertificateResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(missingCertificateResponse.getBody())
        .contains("No certificate found for application id: " + applicationWithoutCertificate);

    UUID missingApplicationId = UUID.randomUUID();
    ResponseEntity<String> missingApplicationResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + missingApplicationId
                + "/certificate",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            String.class);
    assertThat(missingApplicationResponse.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(missingApplicationResponse.getBody())
        .contains("No application found with ID: " + missingApplicationId);
  }

  @Test
  void givenCreatedApplication_whenGetApplication_thenReturnsCurrentStateProjection() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    final UUID involvedChildId = UUID.randomUUID();
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, applyProceedingId);
    Map<String, Object> content = new HashMap<>(request.getApplicationContent());
    Map<String, Object> proceeding = firstProceeding(content);
    proceeding.put("meaning", "Care proceedings");
    proceeding.put("substantiveLevelOfServiceName", "FULL_REPRESENTATION");
    proceeding.put("substantiveCostLimitation", "2500.0");
    proceeding.put(
        "involvedChildren",
        List.of(
            Map.of(
                "id",
                involvedChildId.toString(),
                "firstName",
                "Child",
                "lastName",
                "Example",
                "dateOfBirth",
                "2015-01-02")));
    proceeding.put(
        "scopeLimitations",
        List.of(
            Map.ofEntries(
                Map.entry("id", UUID.randomUUID().toString()),
                Map.entry("type", "LIMITATION"),
                Map.entry("code", "CV117"),
                Map.entry("meaning", "LIMITED"),
                Map.entry("description", "Limited scope"))));
    content.put("proceedings", List.of(proceeding));
    content.put(
        "opponents",
        List.of(Map.of("opponentType", "INDIVIDUAL", "firstName", "Grace", "lastName", "Hopper")));
    request.setApplicationContent(content);

    UUID createdApplicationId = createSubmitted(request, headers());
    ResponseEntity<ApplicationResponse> response = awaitGetApplication(createdApplicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    ApplicationResponse actual = response.getBody();
    assertThat(actual).isNotNull();
    assertThat(actual.getLastUpdated()).isNotNull();
    assertThat(actual.getProceedings())
        .singleElement()
        .satisfies(
            proceedingResponse -> assertThat(proceedingResponse.getProceedingId()).isNotNull());

    ApplicationResponse expected =
        new ApplicationResponse()
            .applicationId(createdApplicationId)
            .status(ApplicationStatus.APPLICATION_SUBMITTED)
            .laaReference("LAA-123")
            .createdAt(actual.getCreatedAt())
            .lastUpdated(actual.getLastUpdated())
            .submittedAt(actual.getLastUpdated())
            .isLead(false)
            .usedDelegatedFunctions(false)
            .autoGranted(AutoGranted.PENDING)
            .decisionStatus(DecisionStatusResponse.PENDING)
            .client(actual.getClient())
            .version(0L)
            .assignmentVersion(0L)
            .provider(
                ProviderResponse.builder()
                    .officeCode("1A001B")
                    .contactEmail("provider@example.com")
                    .build())
            .opponents(
                List.of(
                    new OpponentResponse()
                        .opponentType("INDIVIDUAL")
                        .firstName("Grace")
                        .lastName("Hopper")))
            .proceedings(
                List.of(
                    new ApplicationProceedingResponse()
                        .proceedingId(actual.getProceedings().getFirst().getProceedingId())
                        .leadProceeding(true)
                        .code("SE003")
                        .meaning("Care proceedings")
                        .description("Care order")
                        .matterType("special children act (SCA)")
                        .matterTypeCode("KPBLW")
                        .categoryOfLaw("Family")
                        .categoryOfLawCode("MAT")
                        .clientInvolvementType("Respondent")
                        .clientInvolvementTypeCode("A")
                        .usedDelegatedFunctions(false)
                        .delegatedFunctionsCostLimitation(BigDecimal.ZERO)
                        .substantiveLevelOfServiceCode(3)
                        .substantiveLevelOfServiceName("FULL_REPRESENTATION")
                        .emergencyLevelOfServiceCode(3)
                        .emergencyLevelOfServiceName("Full Representation")
                        .substantiveCostLimitation(new BigDecimal("2500.0"))
                        .meritsDecision(MeritsDecisionStatusResponse.PENDING)
                        .scopeLimitations(
                            List.of(
                                new ScopeLimitationResponse()
                                    .code("CV117")
                                    .type("LIMITATION")
                                    .meaning("LIMITED")
                                    .description("Limited scope")))
                        .involvedChildren(
                            List.of(
                                new InvolvedChildResponse()
                                    .firstName("Child")
                                    .lastName("Example")
                                    .dateOfBirth(LocalDate.of(2015, 1, 2))))));

    assertThat(actual).usingRecursiveComparison().isEqualTo(expected);
  }

  @Test
  void givenUnknownApplication_whenGetApplication_thenReturnsNotFound() {
    UUID applicationId = UUID.randomUUID();

    ResponseEntity<String> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(response.getBody()).contains("No application found with ID: " + applicationId);
  }

  @Test
  void givenIdenticalRetry_whenPostDraftAgain_thenReturnsCreatedIdempotently() {
    UUID applicationId = UUID.randomUUID();
    HttpEntity<uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest> request =
        new HttpEntity<>(
            SubmittedApplicationFixture.draft(
                validCreateApplicationRequest(applicationId, UUID.randomUUID())),
            headers());

    ResponseEntity<Void> firstResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/application-drafts", request, Void.class);

    ResponseEntity<Void> retryResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/application-drafts", request, Void.class);

    assertThat(firstResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(retryResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(retryResponse.getHeaders().getLocation())
        .isEqualTo(firstResponse.getHeaders().getLocation());

    UUID createdApplicationId = applicationId(firstResponse);
    List<Map<String, Object>> events =
        jdbcTemplate.queryForList(
            "SELECT COUNT(*) as cnt FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
            createdApplicationId.toString());
    assertThat(events.getFirst().get("cnt")).isEqualTo(1L);
  }

  @Test
  void givenChangedPayload_whenPostDraftAgain_thenReturnsConflict() {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();

    ResponseEntity<Void> firstResponse =
        post(validCreateApplicationRequest(applicationId, applyProceedingId), headers());

    ResponseEntity<String> conflictResponse =
        post(
            validCreateApplicationRequest(applicationId, UUID.randomUUID()),
            headers(),
            String.class);

    assertThat(firstResponse.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(conflictResponse.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(1);
  }

  @Test
  void givenNullContentId_whenPostDraft_thenReturnsBadRequestWithNoEvent() {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(UUID.randomUUID(), UUID.randomUUID());
    Map<String, Object> contentWithNullId = new HashMap<>(request.getApplicationContent());
    contentWithNullId.put("id", null);
    request.setApplicationContent(contentWithNullId);

    ResponseEntity<String> response = post(request, headers(), String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).contains("Generic Validation Error");
  }

  @Test
  void givenSchemaInvalidRequest_whenPostDraft_thenReturnsBadRequest() {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(UUID.randomUUID(), UUID.randomUUID());
    Map<String, Object> invalidContent = new HashMap<>(request.getApplicationContent());
    invalidContent.remove("submittedAt");
    request.setApplicationContent(invalidContent);

    ResponseEntity<String> response = post(request, headers(), String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).contains("Generic Validation Error");
  }

  @Test
  void givenContentWithoutLeadProceeding_whenPostDraft_thenReturnsBadRequest() {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(UUID.randomUUID(), UUID.randomUUID());
    Map<String, Object> content = new HashMap<>(request.getApplicationContent());
    Map<String, Object> proceeding = firstProceeding(content);
    proceeding.put("leadProceeding", false);
    content.put("proceedings", List.of(proceeding));
    request.setApplicationContent(content);

    ResponseEntity<String> response = post(request, headers(1), String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).contains("No lead proceeding found in application content");
  }

  @Test
  void givenUnparseableSubmissionTimestamp_whenPostDraft_thenReturnsBadRequest() {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(UUID.randomUUID(), UUID.randomUUID());
    Map<String, Object> content = new HashMap<>(request.getApplicationContent());
    content.put("submittedAt", "not-an-instant");
    request.setApplicationContent(content);

    ResponseEntity<String> response = post(request, headers(), String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody())
        .contains("submittedAt")
        .contains("must be a valid RFC 3339 date-time");
  }

  @Test
  void givenInvalidContentType_whenPostDraft_thenReturnsBadRequest() {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(UUID.randomUUID(), UUID.randomUUID());
    Map<String, Object> content = new HashMap<>(request.getApplicationContent());
    Map<String, Object> proceeding = firstProceeding(content);
    proceeding.put("substantiveCostLimitation", "not-a-number");
    content.put("proceedings", List.of(proceeding));
    request.setApplicationContent(content);

    ResponseEntity<String> response = post(request, headers(), String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody()).contains("substantiveCostLimitation");
  }

  @Test
  void givenBeanInvalidRequest_whenPostDraft_thenReturnsBadRequest() {
    ApplicationCreateRequest request =
        validCreateApplicationRequest(UUID.randomUUID(), UUID.randomUUID());
    request.setLaaReference(null);

    // Use valid auth headers but send invalid request body bean
    HttpHeaders validHeaders = headers();
    ResponseEntity<String> response = post(request, validHeaders, String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
  }

  @Test
  void givenConcurrentIdenticalRequests_whenPosted_thenBothSucceedWithOneCreationEvent()
      throws Exception {
    UUID applicationId = UUID.randomUUID();
    UUID applyProceedingId = UUID.randomUUID();
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, applyProceedingId);
    HttpEntity<uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest> entity =
        new HttpEntity<>(SubmittedApplicationFixture.draft(request), headers());

    CyclicBarrier barrier = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CompletableFuture<ResponseEntity<Void>> f1 =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  barrier.await(10, TimeUnit.SECONDS);
                  return restTemplate.postForEntity(
                      "http://localhost:" + port + "/api/v0/application-drafts",
                      entity,
                      Void.class);
                } catch (Exception e) {
                  throw new RuntimeException(e);
                }
              },
              executor);
      CompletableFuture<ResponseEntity<Void>> f2 =
          CompletableFuture.supplyAsync(
              () -> {
                try {
                  barrier.await(10, TimeUnit.SECONDS);
                  return restTemplate.postForEntity(
                      "http://localhost:" + port + "/api/v0/application-drafts",
                      entity,
                      Void.class);
                } catch (Exception e) {
                  throw new RuntimeException(e);
                }
              },
              executor);

      ResponseEntity<Void> r1 = f1.get(20, TimeUnit.SECONDS);
      ResponseEntity<Void> r2 = f2.get(20, TimeUnit.SECONDS);

      // Both requests must resolve successfully regardless of which wins the concurrency race.
      assertThat(r1.getStatusCode().is2xxSuccessful()).isTrue();
      assertThat(r2.getStatusCode().is2xxSuccessful()).isTrue();
    } finally {
      executor.shutdown();
    }

    // The event store must contain exactly one draft-start event.
    List<Map<String, Object>> events =
        jdbcTemplate.queryForList(
            "SELECT payload_type, sequence_number FROM axon.domain_event_entry "
                + "WHERE aggregate_identifier = ? ORDER BY sequence_number",
            applicationId.toString());
    assertThat(events)
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.get("payload_type")).asString().contains("ApplicationDraftStarted");
              assertThat(event.get("sequence_number")).isEqualTo(0L);
            });
  }

  @Test
  void givenConcurrentDecisionsAtSameVersion_whenPatched_thenOnlyOneDecisionIsCommitted()
      throws Exception {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    markReadyForManualDecision(applicationId);
    assignForManualDecision(applicationId);
    UUID proceedingId =
        projectionAwaiter.awaitApplication(applicationId).getProceedings().getFirst().getId();
    MakeDecisionRequest request =
        MakeDecisionRequest.builder()
            .applicationVersion(1L)
            .overallDecision(DecisionStatus.REFUSED)
            .eventHistory(EventHistoryRequest.builder().eventDescription("Concurrent").build())
            .proceedings(
                List.of(
                    MakeDecisionProceedingRequest.builder()
                        .proceedingId(proceedingId)
                        .meritsDecision(
                            MeritsDecisionDetailsRequest.builder()
                                .decision(MeritsDecisionStatus.REFUSED)
                                .reason("Insufficient evidence")
                                .justification("Concurrent decision")
                                .build())
                        .build()))
            .build();
    HttpEntity<MakeDecisionRequest> entity = new HttpEntity<>(request, headers());
    String url = "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/decision";
    CyclicBarrier barrier = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CompletableFuture<ResponseEntity<Void>> first =
          concurrentPatch(executor, barrier, url, entity);
      CompletableFuture<ResponseEntity<Void>> second =
          concurrentPatch(executor, barrier, url, entity);

      assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
          .extracting(ResponseEntity::getStatusCode)
          .containsExactlyInAnyOrder(HttpStatus.NO_CONTENT, HttpStatus.CONFLICT);
    } finally {
      executor.shutdown();
    }

    assertThat(projectionAwaiter.awaitApplicationVersion(applicationId, 2L).getApplicationVersion())
        .isEqualTo(2L);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isEqualTo(3);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(5);
  }

  @Test
  void givenConcurrentManualReadinessAtSameVersion_whenPatched_thenOnlyOneOutcomeIsCommitted()
      throws Exception {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);
    ManualOutcomeRequest request = new ManualOutcomeRequest(AutoGrantOutcome.MANUAL);
    HttpEntity<ManualOutcomeRequest> entity = new HttpEntity<>(request, headers());
    String url =
        "http://localhost:"
            + port
            + "/api/v0/applications/"
            + applicationId
            + "/auto-grant-outcome";
    CyclicBarrier barrier = new CyclicBarrier(2);
    ExecutorService executor = Executors.newFixedThreadPool(2);
    try {
      CompletableFuture<ResponseEntity<Void>> first =
          concurrentPatch(executor, barrier, url, entity);
      CompletableFuture<ResponseEntity<Void>> second =
          concurrentPatch(executor, barrier, url, entity);

      assertThat(List.of(first.get(20, TimeUnit.SECONDS), second.get(20, TimeUnit.SECONDS)))
          .extracting(ResponseEntity::getStatusCode)
          .containsExactlyInAnyOrder(HttpStatus.NO_CONTENT, HttpStatus.OK);
    } finally {
      executor.shutdown();
    }

    assertThat(projectionAwaiter.awaitApplicationVersion(applicationId, 1L).getAutoGranted())
        .isEqualTo(AutoGrantedState.MANUAL);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isEqualTo(2);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                applicationId.toString()))
        .isEqualTo(3);
  }

  private void markReadyForManualDecision(UUID applicationId) {
    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/auto-grant-outcome",
            HttpMethod.PATCH,
            new HttpEntity<>(new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);
  }

  private UUID assignForManualDecision(UUID applicationId) {
    UUID caseworkerId = TestJwtDecoderConfig.CASEWORKER_ID;
    ResponseEntity<WorkListAssignResponse> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + applicationId + "/assign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListAssignRequest(0L), headers()),
            WorkListAssignResponse.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody().getAssignedItems())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.getItemId()).isEqualTo(applicationId);
              assertThat(item.getLaaReference()).isEqualTo("LAA-123");
            });
    assertThat(projectionAwaiter.awaitApplicationVersion(applicationId, 1L).getCaseworkerId())
        .isEqualTo(caseworkerId);
    return caseworkerId;
  }

  private <T> CompletableFuture<ResponseEntity<Void>> concurrentPatch(
      ExecutorService executor, CyclicBarrier barrier, String url, HttpEntity<T> entity) {
    return CompletableFuture.supplyAsync(
        () -> {
          try {
            barrier.await(10, TimeUnit.SECONDS);
            return restTemplate.exchange(url, HttpMethod.PATCH, entity, Void.class);
          } catch (Exception exception) {
            throw new RuntimeException(exception);
          }
        },
        executor);
  }

  @Test
  void givenNoToken_whenCallingSecuredEndpoints_thenReturnsUnauthorized() {
    UUID applicationId = UUID.randomUUID();

    assertUnauthorized(HttpMethod.GET, "/api/v0/applications", null);
    assertUnauthorized(HttpMethod.GET, "/api/v0/applications/" + applicationId, null);
    assertUnauthorized(
        HttpMethod.GET, "/api/v0/applications/" + applicationId + "/certificate", null);
    assertUnauthorized(HttpMethod.GET, "/api/v0/applications/" + applicationId + "/notes", null);
    assertUnauthorized(
        HttpMethod.GET, "/api/v0/applications/" + applicationId + "/history-search", null);
    assertUnauthorized(HttpMethod.POST, "/api/v0/application-drafts", null);
    assertUnauthorized(
        HttpMethod.POST, "/api/v0/application-drafts/" + applicationId + "/submit", null);
    assertUnauthorized(
        HttpMethod.PATCH, "/api/v0/applications/" + applicationId + "/decision", decisionBody());
    assertUnauthorized(
        HttpMethod.PATCH,
        "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
        autoGrantOutcomeBody());
    assertUnauthorized(
        HttpMethod.POST,
        "/api/v0/applications/" + applicationId + "/notes",
        new CreateNoteRequest("note"));
  }

  @Test
  void givenUnknownToken_whenCallingSecuredEndpoints_thenReturnsForbidden() {
    UUID applicationId = UUID.randomUUID();
    assertForbidden(HttpMethod.GET, "/api/v0/applications", null);
    assertForbidden(HttpMethod.GET, "/api/v0/applications/" + applicationId, null);
    assertForbidden(HttpMethod.GET, "/api/v0/applications/" + applicationId + "/certificate", null);
    assertForbidden(HttpMethod.GET, "/api/v0/applications/" + applicationId + "/notes", null);
    assertForbidden(
        HttpMethod.GET, "/api/v0/applications/" + applicationId + "/history-search", null);
    assertForbidden(HttpMethod.POST, "/api/v0/application-drafts", null);
    assertForbidden(
        HttpMethod.POST, "/api/v0/application-drafts/" + applicationId + "/submit", null);
    assertForbidden(
        HttpMethod.PATCH, "/api/v0/applications/" + applicationId + "/decision", decisionBody());
    assertForbidden(
        HttpMethod.PATCH,
        "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
        autoGrantOutcomeBody());
    assertForbidden(
        HttpMethod.POST,
        "/api/v0/applications/" + applicationId + "/notes",
        new CreateNoteRequest("note"));
  }

  private MakeDecisionRequest decisionBody() {
    return MakeDecisionRequest.builder()
        .applicationVersion(0L)
        .overallDecision(DecisionStatus.REFUSED)
        .autoGranted(false)
        .eventHistory(EventHistoryRequest.builder().eventDescription("decision").build())
        .proceedings(
            List.of(
                MakeDecisionProceedingRequest.builder()
                    .proceedingId(UUID.randomUUID())
                    .meritsDecision(
                        MeritsDecisionDetailsRequest.builder()
                            .decision(MeritsDecisionStatus.REFUSED)
                            .reason("reason")
                            .justification("justification")
                            .build())
                    .build()))
        .build();
  }

  private ManualOutcomeRequest autoGrantOutcomeBody() {
    return new ManualOutcomeRequest(AutoGrantOutcome.MANUAL);
  }

  private void assertUnauthorized(HttpMethod method, String path, Object body) {
    ResponseEntity<String> response =
        restTemplate.exchange(
            "http://localhost:" + port + path,
            method,
            new HttpEntity<>(body, headersWithoutAuth()),
            String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  private void assertForbidden(HttpMethod method, String path, Object body) {
    ResponseEntity<String> response =
        restTemplate.exchange(
            "http://localhost:" + port + path,
            method,
            new HttpEntity<>(body, headersWithUnknownToken()),
            String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
  }

  private ResponseEntity<Void> post(ApplicationCreateRequest request, HttpHeaders headers) {
    return restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v0/application-drafts",
        new HttpEntity<>(SubmittedApplicationFixture.draft(request), headers),
        Void.class);
  }

  private ResponseEntity<String> post(
      ApplicationCreateRequest request, HttpHeaders headers, Class<String> responseType) {
    return restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v0/application-drafts",
        new HttpEntity<>(SubmittedApplicationFixture.draft(request), headers),
        responseType);
  }

  private UUID createSubmitted(ApplicationCreateRequest request, HttpHeaders headers) {
    return SubmittedApplicationFixture.create(
        restTemplate, "http://localhost:" + port, headers, request);
  }

  @Test
  void givenExistingApplication_whenCreateNote_thenReturns204AndPersistsNoteInApplicationData() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/notes",
            HttpMethod.POST,
            new HttpEntity<>(new CreateNoteRequest("Integration test note"), headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);

    // applicationDataVersion advances to 1; applicationVersion stays at 0
    ApplicationReadModel model = projectionAwaiter.awaitApplicationVersion(applicationId, 1L);
    assertThat(model.getApplicationVersion()).isEqualTo(0L);

    // Note text persisted in application_data JSONB at version 1
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT payload -> 'notes' -> 0 ->> 'noteText' FROM axon.application_data"
                    + " WHERE application_id = ? AND version = 1",
                String.class,
                applicationId))
        .isEqualTo("Integration test note");

    // NoteCreatedEvent is thin — note text must not appear in the event stream
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT convert_from(payload, 'UTF8') FROM axon.domain_event_entry"
                    + " WHERE aggregate_identifier = ? AND sequence_number = 2",
                String.class,
                applicationId.toString()))
        .contains("applicationDataVersion")
        .doesNotContain("Integration test note");

    awaitHistoryTypes(applicationId, "APPLICATION_CREATED", "APPLICATION_NOTE_CREATED");

    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search?eventType=APPLICATION_NOTE_CREATED",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);
    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(historyResponse.getBody().getEvents())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getDomainEventType().getValue())
                  .isEqualTo("APPLICATION_NOTE_CREATED");
              assertThat(event.getEventDescription()).isEqualTo("Integration test note");
              assertThat(event.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID);
            });
  }

  @Test
  void givenAssignedApplication_whenUnassigned_thenHistoryRecordsAuthenticatedCaseworker() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);
    markReadyForManualDecision(applicationId);

    ResponseEntity<Void> assignResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + applicationId + "/assign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListAssignRequest(0L), headers()),
            Void.class);
    assertThat(assignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    ResponseEntity<Void> unassignResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + applicationId + "/unassign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListUnassignRequest(1L), headers()),
            Void.class);
    assertThat(unassignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    awaitHistoryTypes(
        applicationId,
        "APPLICATION_CREATED",
        "ASSIGN_APPLICATION_TO_CASEWORKER",
        "UNASSIGN_APPLICATION_TO_CASEWORKER");
    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search?eventType=UNASSIGN_APPLICATION_TO_CASEWORKER",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);

    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(historyResponse.getBody().getEvents())
        .singleElement()
        .satisfies(
            event -> {
              assertThat(event.getDomainEventType().getValue())
                  .isEqualTo("UNASSIGN_APPLICATION_TO_CASEWORKER");
              assertThat(event.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID);
            });
  }

  @Test
  void givenErasedSubmittedContent_whenCreateNote_thenReturns404WithoutWriting() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);
    assertThat(
            jdbcTemplate.update(
                "UPDATE axon.event_content SET content = '{}'::jsonb, erased_at = now()"
                    + " WHERE event_id = (SELECT event_identifier FROM axon.domain_event_entry"
                    + " WHERE aggregate_identifier = ? AND sequence_number = 1)",
                applicationId.toString()))
        .isOne();

    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/notes",
            HttpMethod.POST,
            new HttpEntity<>(new CreateNoteRequest("Should fail"), headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.application_data WHERE application_id = ?",
                Integer.class,
                applicationId))
        .isOne();
  }

  @Test
  void givenNoApplication_whenCreateNote_thenReturns404() {
    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + UUID.randomUUID() + "/notes",
            HttpMethod.POST,
            new HttpEntity<>(new CreateNoteRequest("Should fail"), headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void givenApplicationWithNote_whenGetNotes_thenReturnsNoteInResponse() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    restTemplate.exchange(
        "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/notes",
        HttpMethod.POST,
        new HttpEntity<>(new CreateNoteRequest("Hello from GET notes test"), headers()),
        Void.class);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);

    ResponseEntity<String> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/notes",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            String.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).contains("Hello from GET notes test");
  }

  @Test
  void givenNoApplication_whenGetNotes_thenReturns404() {
    ResponseEntity<Void> response =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/applications/" + UUID.randomUUID() + "/notes",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            Void.class);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void givenApplicationWithPriorAuthority_whenGetHistory_thenReturnsPriorAuthoritiesSection() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    restTemplate.exchange(
        "http://localhost:"
            + port
            + "/api/v0/applications/"
            + applicationId
            + "/auto-grant-outcome",
        HttpMethod.PATCH,
        new HttpEntity<>(
            new AutoGrantedOutcomeRequest(
                AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "PA-CERT-001")),
            headers()),
        Void.class);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);

    ResponseEntity<String> paResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/prior-authorities",
            new HttpEntity<>(fixedRateExpertDraftRequest(applicationId), headers()),
            String.class);
    assertThat(paResponse.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    UUID priorAuthorityId =
        UUID.fromString(
            objectMapper.readTree(paResponse.getBody()).get("priorAuthorityId").asText());
    ResponseEntity<String> submitResponse =
        restTemplate.postForEntity(
            "http://localhost:"
                + port
                + "/api/v0/prior-authorities/"
                + priorAuthorityId
                + "/submit",
            new HttpEntity<>(null, headers()),
            String.class);
    assertThat(submitResponse.getStatusCode()).isIn(HttpStatus.OK, HttpStatus.ACCEPTED);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(() -> priorAuthorityHistoryEvents(applicationId), rows -> rows.size() == 1);

    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);
    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(historyResponse.getBody().getPriorAuthorities()).hasSize(1);
    PriorAuthorityHistoryGroup group = historyResponse.getBody().getPriorAuthorities().get(0);
    assertThat(group.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
    assertThat(group.getPriorAuthorityType()).isEqualTo(PriorAuthorityType.EXPERT);
    assertThat(group.getEvents()).hasSize(1);
    assertThat(group.getEvents().getFirst().getEventType())
        .isEqualTo(PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED);
    assertThat(group.getEvents().getFirst().getCaseworkerId())
        .isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID);
    assertThat(historyResponse.getBody().getEvents()).isNotEmpty();
  }

  @Test
  void
      givenSubmittedPriorAuthorityAssignedToCaseworker_whenGetHistory_thenIncludesAssignmentEvent() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    restTemplate.exchange(
        "http://localhost:"
            + port
            + "/api/v0/applications/"
            + applicationId
            + "/auto-grant-outcome",
        HttpMethod.PATCH,
        new HttpEntity<>(
            new AutoGrantedOutcomeRequest(
                AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "PA-CERT-002")),
            headers()),
        Void.class);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);

    ResponseEntity<String> paResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/prior-authorities",
            new HttpEntity<>(fixedRateExpertDraftRequest(applicationId), headers()),
            String.class);
    assertThat(paResponse.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    UUID priorAuthorityId =
        UUID.fromString(
            objectMapper.readTree(paResponse.getBody()).get("priorAuthorityId").asText());

    ResponseEntity<String> submitResponse =
        restTemplate.postForEntity(
            "http://localhost:"
                + port
                + "/api/v0/prior-authorities/"
                + priorAuthorityId
                + "/submit",
            new HttpEntity<>(null, headers()),
            String.class);
    assertThat(submitResponse.getStatusCode()).isIn(HttpStatus.OK, HttpStatus.ACCEPTED);

    ResponseEntity<Void> assignResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + priorAuthorityId + "/assign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListAssignRequest(0L), headers()),
            Void.class);
    assertThat(assignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(() -> priorAuthorityHistoryEvents(applicationId), rows -> rows.size() == 2);

    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);
    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(historyResponse.getBody().getPriorAuthorities()).hasSize(1);
    PriorAuthorityHistoryGroup group = historyResponse.getBody().getPriorAuthorities().get(0);
    assertThat(group.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
    assertThat(group.getPriorAuthorityType()).isEqualTo(PriorAuthorityType.EXPERT);
    assertThat(group.getEvents()).hasSize(2);
    assertThat(group.getEvents())
        .extracting(event -> event.getEventType())
        .containsExactlyInAnyOrder(
            PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED,
            PriorAuthorityEventType.ASSIGN_APPLICATION_TO_CASEWORKER);
    assertThat(group.getEvents())
        .extracting(event -> event.getCaseworkerId())
        .allSatisfy(
            caseworkerId -> assertThat(caseworkerId).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID));
  }

  @Test
  void
      givenAssignedPriorAuthorityUnassignedFromCaseworker_whenGetHistory_thenIncludesUnassignmentEvent() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    restTemplate.exchange(
        "http://localhost:"
            + port
            + "/api/v0/applications/"
            + applicationId
            + "/auto-grant-outcome",
        HttpMethod.PATCH,
        new HttpEntity<>(
            new AutoGrantedOutcomeRequest(
                AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "PA-CERT-003")),
            headers()),
        Void.class);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);

    ResponseEntity<String> paResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/prior-authorities",
            new HttpEntity<>(fixedRateExpertDraftRequest(applicationId), headers()),
            String.class);
    assertThat(paResponse.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    UUID priorAuthorityId =
        UUID.fromString(
            objectMapper.readTree(paResponse.getBody()).get("priorAuthorityId").asText());

    ResponseEntity<String> submitResponse =
        restTemplate.postForEntity(
            "http://localhost:"
                + port
                + "/api/v0/prior-authorities/"
                + priorAuthorityId
                + "/submit",
            new HttpEntity<>(null, headers()),
            String.class);
    assertThat(submitResponse.getStatusCode()).isIn(HttpStatus.OK, HttpStatus.ACCEPTED);

    ResponseEntity<WorkListAssignResponse> assignResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + priorAuthorityId + "/assign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListAssignRequest(0L), headers()),
            WorkListAssignResponse.class);
    assertThat(assignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(assignResponse.getBody().getAssignedItems())
        .singleElement()
        .satisfies(
            item -> {
              assertThat(item.getItemId()).isEqualTo(priorAuthorityId);
              assertThat(item.getLaaReference()).isEqualTo("LAA-123");
            });

    ResponseEntity<Void> unassignResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + priorAuthorityId + "/unassign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListUnassignRequest(1L), headers()),
            Void.class);
    assertThat(unassignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(() -> priorAuthorityHistoryEvents(applicationId), rows -> rows.size() == 3);

    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);
    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(historyResponse.getBody().getPriorAuthorities()).hasSize(1);
    PriorAuthorityHistoryGroup group = historyResponse.getBody().getPriorAuthorities().getFirst();
    assertThat(group.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
    assertThat(group.getPriorAuthorityType()).isEqualTo(PriorAuthorityType.EXPERT);
    assertThat(group.getEvents()).hasSize(3);
    assertThat(group.getEvents())
        .extracting(event -> event.getEventType())
        .containsExactlyInAnyOrder(
            PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED,
            PriorAuthorityEventType.UNASSIGN_APPLICATION_TO_CASEWORKER,
            PriorAuthorityEventType.ASSIGN_APPLICATION_TO_CASEWORKER);
    assertThat(group.getEvents())
        .filteredOn(
            event -> event.getEventType().equals(PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID));
    assertThat(group.getEvents())
        .filteredOn(
            event ->
                event
                    .getEventType()
                    .equals(PriorAuthorityEventType.ASSIGN_APPLICATION_TO_CASEWORKER))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID));
    assertThat(group.getEvents())
        .filteredOn(
            event ->
                event
                    .getEventType()
                    .equals(PriorAuthorityEventType.UNASSIGN_APPLICATION_TO_CASEWORKER))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID));
  }

  @Test
  void
      givenSubmittedPriorAuthorityReassignedToDifferentCaseworker_whenGetHistory_thenIncludesAllAssignmentEvents() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    restTemplate.exchange(
        "http://localhost:"
            + port
            + "/api/v0/applications/"
            + applicationId
            + "/auto-grant-outcome",
        HttpMethod.PATCH,
        new HttpEntity<>(
            new AutoGrantedOutcomeRequest(
                AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "PA-CERT-004")),
            headers()),
        Void.class);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);

    ResponseEntity<String> paResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/prior-authorities",
            new HttpEntity<>(fixedRateExpertDraftRequest(applicationId), headers()),
            String.class);
    assertThat(paResponse.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    UUID priorAuthorityId =
        UUID.fromString(
            objectMapper.readTree(paResponse.getBody()).get("priorAuthorityId").asText());

    ResponseEntity<String> submitResponse =
        restTemplate.postForEntity(
            "http://localhost:"
                + port
                + "/api/v0/prior-authorities/"
                + priorAuthorityId
                + "/submit",
            new HttpEntity<>(null, headers()),
            String.class);
    assertThat(submitResponse.getStatusCode()).isIn(HttpStatus.OK, HttpStatus.ACCEPTED);

    ResponseEntity<Void> firstAssign =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + priorAuthorityId + "/assign",
            HttpMethod.POST,
            new HttpEntity<>(
                new WorkListAssignRequest(0L), headers(TestJwtDecoderConfig.BEARER_TOKEN)),
            Void.class);
    assertThat(firstAssign.getStatusCode()).isEqualTo(HttpStatus.OK);

    ResponseEntity<Void> unassign =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + priorAuthorityId + "/unassign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListUnassignRequest(1L), headers()),
            Void.class);
    assertThat(unassign.getStatusCode()).isEqualTo(HttpStatus.OK);

    ResponseEntity<Void> secondAssign =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + priorAuthorityId + "/assign",
            HttpMethod.POST,
            new HttpEntity<>(
                new WorkListAssignRequest(2L), headers(TestJwtDecoderConfig.OTHER_BEARER_TOKEN)),
            Void.class);
    assertThat(secondAssign.getStatusCode()).isEqualTo(HttpStatus.OK);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(() -> priorAuthorityHistoryEvents(applicationId), rows -> rows.size() == 4);

    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);
    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(historyResponse.getBody().getPriorAuthorities()).hasSize(1);
    PriorAuthorityHistoryGroup group = historyResponse.getBody().getPriorAuthorities().get(0);
    assertThat(group.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
    assertThat(group.getPriorAuthorityType()).isEqualTo(PriorAuthorityType.EXPERT);
    assertThat(group.getEvents()).hasSize(4);
    assertThat(group.getEvents())
        .extracting(event -> event.getEventType())
        .containsExactlyInAnyOrder(
            PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED,
            PriorAuthorityEventType.UNASSIGN_APPLICATION_TO_CASEWORKER,
            PriorAuthorityEventType.ASSIGN_APPLICATION_TO_CASEWORKER,
            PriorAuthorityEventType.ASSIGN_APPLICATION_TO_CASEWORKER);
    assertThat(group.getEvents())
        .filteredOn(
            event -> event.getEventType().equals(PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID));
    assertThat(group.getEvents())
        .filteredOn(
            event ->
                event
                    .getEventType()
                    .equals(PriorAuthorityEventType.UNASSIGN_APPLICATION_TO_CASEWORKER))
        .singleElement()
        .satisfies(
            event ->
                assertThat(event.getCaseworkerId()).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID));

    assertThat(group.getEvents())
        .filteredOn(
            event ->
                event
                    .getEventType()
                    .equals(PriorAuthorityEventType.ASSIGN_APPLICATION_TO_CASEWORKER))
        .hasSize(2)
        .allSatisfy(event -> assertThat(event.getCaseworkerId()).isNotNull());
  }

  @Test
  void
      givenMultiplePriorAuthoritiesWithOneAssigned_whenGetHistory_thenAssignmentEventAttachedToCorrectGroup() {
    UUID applicationId = UUID.randomUUID();
    createSubmitted(validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers());
    projectionAwaiter.awaitApplication(applicationId);

    restTemplate.exchange(
        "http://localhost:"
            + port
            + "/api/v0/applications/"
            + applicationId
            + "/auto-grant-outcome",
        HttpMethod.PATCH,
        new HttpEntity<>(
            new AutoGrantedOutcomeRequest(
                AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "PA-CERT-005")),
            headers()),
        Void.class);
    projectionAwaiter.awaitApplicationVersion(applicationId, 1L);

    ResponseEntity<String> firstPaResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/prior-authorities",
            new HttpEntity<>(fixedRateExpertDraftRequest(applicationId), headers()),
            String.class);
    assertThat(firstPaResponse.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    UUID firstPriorAuthorityId =
        UUID.fromString(
            objectMapper.readTree(firstPaResponse.getBody()).get("priorAuthorityId").asText());
    restTemplate.postForEntity(
        "http://localhost:"
            + port
            + "/api/v0/prior-authorities/"
            + firstPriorAuthorityId
            + "/submit",
        new HttpEntity<>(null, headers()),
        String.class);

    ResponseEntity<String> secondPaResponse =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/prior-authorities",
            new HttpEntity<>(fixedRateExpertDraftRequest(applicationId), headers()),
            String.class);
    assertThat(secondPaResponse.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    UUID secondPriorAuthorityId =
        UUID.fromString(
            objectMapper.readTree(secondPaResponse.getBody()).get("priorAuthorityId").asText());
    restTemplate.postForEntity(
        "http://localhost:"
            + port
            + "/api/v0/prior-authorities/"
            + secondPriorAuthorityId
            + "/submit",
        new HttpEntity<>(null, headers()),
        String.class);

    ResponseEntity<Void> assignResponse =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v0/work-list/" + secondPriorAuthorityId + "/assign",
            HttpMethod.POST,
            new HttpEntity<>(new WorkListAssignRequest(0L), headers()),
            Void.class);
    assertThat(assignResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    await()
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(() -> priorAuthorityHistoryEvents(applicationId), rows -> rows.size() == 3);

    ResponseEntity<ApplicationHistoryResponse> historyResponse =
        restTemplate.exchange(
            "http://localhost:"
                + port
                + "/api/v0/applications/"
                + applicationId
                + "/history-search",
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationHistoryResponse.class);
    assertThat(historyResponse.getStatusCode()).isEqualTo(HttpStatus.OK);

    assertThat(historyResponse.getBody().getPriorAuthorities()).hasSize(2);

    PriorAuthorityHistoryGroup assignedGroup =
        historyResponse.getBody().getPriorAuthorities().stream()
            .filter(g -> g.getPriorAuthorityId().equals(secondPriorAuthorityId))
            .findFirst()
            .orElseThrow();
    assertThat(assignedGroup.getPriorAuthorityType()).isEqualTo(PriorAuthorityType.EXPERT);
    assertThat(assignedGroup.getEvents()).hasSize(2);
    assertThat(assignedGroup.getEvents())
        .extracting(event -> event.getEventType())
        .containsExactlyInAnyOrder(
            PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED,
            PriorAuthorityEventType.ASSIGN_APPLICATION_TO_CASEWORKER);

    assertThat(assignedGroup.getEvents())
        .extracting(event -> event.getCaseworkerId())
        .allSatisfy(
            caseworkerId -> assertThat(caseworkerId).isEqualTo(TestJwtDecoderConfig.CASEWORKER_ID));

    PriorAuthorityHistoryGroup untouchedGroup =
        historyResponse.getBody().getPriorAuthorities().stream()
            .filter(g -> g.getPriorAuthorityId().equals(firstPriorAuthorityId))
            .findFirst()
            .orElseThrow();
    assertThat(untouchedGroup.getPriorAuthorityType()).isEqualTo(PriorAuthorityType.EXPERT);
    assertThat(untouchedGroup.getEvents()).hasSize(1);
    assertThat(untouchedGroup.getEvents().getFirst().getEventType())
        .isEqualTo(PriorAuthorityEventType.PRIOR_AUTHORITY_SUBMITTED);
  }

  private CreatePriorAuthorityDraftRequest fixedRateExpertDraftRequest(UUID applicationId) {
    return CreatePriorAuthorityDraftRequest.builder()
        .applicationId(applicationId)
        .priorAuthorityType(PriorAuthorityType.EXPERT)
        .justification("Expert witness required")
        .expertDetails(
            ExpertDetails.builder()
                .expertType("Pathologist")
                .expertFullName("Dr. Fixed Rate")
                .expertPostcode("EC1A 1BB")
                .expertCosts(
                    ExpertCosts.builder()
                        .billingType(BillingType.FIXED_RATE)
                        .totalAmount(BigDecimal.valueOf(900.0))
                        .costsSharedWithOtherParties(false)
                        .build())
                .build())
        .build();
  }

  private HttpHeaders headers() {
    return headers(1);
  }

  private HttpHeaders headers(String bearerToken) {
    return headers(1, bearerToken);
  }

  private HttpHeaders headers(int schemaVersion) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", String.valueOf(schemaVersion));
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);
    return headers;
  }

  private HttpHeaders headers(int schemaVersion, String bearerAuthToken) {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", String.valueOf(schemaVersion));
    headers.setBearerAuth(bearerAuthToken);
    return headers;
  }

  private HttpHeaders headersWithoutAuth() {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    return headers;
  }

  private HttpHeaders headersWithUnknownToken() {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.setBearerAuth("unknown-token");
    return headers;
  }

  private UUID applicationId(ResponseEntity<Void> response) {
    assertThat(response.getStatusCode()).isIn(HttpStatus.CREATED, HttpStatus.ACCEPTED);
    assertThat(response.getHeaders().getLocation()).isNotNull();
    return UUID.fromString(
        response.getHeaders().getLocation().getPath().replace("/api/v0/application-drafts/", ""));
  }

  private Map<String, Object> firstProceeding(Map<String, Object> applicationContent) {
    Map<?, ?> source = (Map<?, ?>) ((List<?>) applicationContent.get("proceedings")).getFirst();
    Map<String, Object> proceeding = new HashMap<>();
    source.forEach((key, value) -> proceeding.put(key.toString(), value));
    return proceeding;
  }

  private ResponseEntity<ApplicationResponse> awaitGetApplication(UUID applicationId) {
    ResponseEntity<String> response =
        await()
            .alias("application to be available from the query projection: " + applicationId)
            .atMost(15, TimeUnit.SECONDS)
            .pollInterval(100, TimeUnit.MILLISECONDS)
            .until(
                () ->
                    restTemplate.exchange(
                        "http://localhost:" + port + "/api/v0/applications/" + applicationId,
                        HttpMethod.GET,
                        new HttpEntity<>(headers()),
                        String.class),
                candidate -> candidate.getStatusCode() == HttpStatus.OK);
    return new ResponseEntity<>(
        objectMapper.readValue(response.getBody(), ApplicationResponse.class),
        response.getHeaders(),
        response.getStatusCode());
  }

  @Test
  void
      givenLifecycleStreamPointsToMissingEvent_whenGetHistory_thenReturnsHttp500WithStableDetail() {
    UUID applicationId = UUID.randomUUID();
    String missingEventId = UUID.randomUUID().toString();
    jdbcTemplate.update(
        """
        INSERT INTO axon.lifecycle_stream
            (genesis_id, source, event_identifier, event_name, occurred_at)
        VALUES (?, 'data-access-api', ?, 'ApplicationCreatedEvent', now())
        """,
        applicationId,
        missingEventId);

    try {
      ResponseEntity<String> response =
          restTemplate.exchange(
              "http://localhost:"
                  + port
                  + "/api/v0/applications/"
                  + applicationId
                  + "/history-search",
              HttpMethod.GET,
              new HttpEntity<>(headers()),
              String.class);

      assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
      assertThat(response.getBody())
          .contains("Application history data is inconsistent")
          .doesNotContain(applicationId.toString())
          .doesNotContain(missingEventId);
    } finally {
      jdbcTemplate.update("DELETE FROM axon.lifecycle_stream WHERE genesis_id = ?", applicationId);
    }
  }

  private List<ApplicationHistoryEventResult> awaitHistory(UUID applicationId, int expectedCount) {
    return await()
        .alias("application history to contain " + expectedCount + " events for " + applicationId)
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(() -> history(applicationId), history -> history.size() == expectedCount);
  }

  private List<ApplicationHistoryEventResult> awaitHistoryTypes(
      UUID applicationId, String... expectedEventTypes) {
    List<String> expected = List.of(expectedEventTypes);
    return await()
        .alias("application history to contain " + expected + " for " + applicationId)
        .atMost(10, TimeUnit.SECONDS)
        .pollInterval(50, TimeUnit.MILLISECONDS)
        .until(
            () -> history(applicationId),
            history -> {
              List<String> actual =
                  history.stream().map(ApplicationHistoryEventResult::eventType).toList();
              return actual.size() == expected.size()
                  && new HashSet<>(actual).equals(new HashSet<>(expected));
            });
  }

  private ApplicationHistoryResult historyResult(UUID applicationId) {
    return queryGateway
        .query(
            new FindApplicationHistoryQuery(
                applicationId,
                Arrays.stream(DomainEventType.values()).map(DomainEventType::getValue).toList()),
            ApplicationHistoryResult.class)
        .join();
  }

  private List<ApplicationHistoryEventResult> history(UUID applicationId) {
    return historyResult(applicationId).applicationHistoryEvents();
  }

  private List<?> priorAuthorityHistoryEvents(UUID applicationId) {
    return historyResult(applicationId).priorAuthorityHistoryGroups().stream()
        .flatMap(group -> group.events().stream())
        .toList();
  }

  private static List<String> expectedMigrationVersions() throws IOException {
    Resource[] resources =
        new PathMatchingResourcePatternResolver().getResources("classpath:db/migration/V*__*.sql");
    return Stream.of(resources)
        .map(Resource::getFilename)
        .map(PostgresAxonIntegrationTest::extractVersionNumber)
        .flatMap(Optional::stream)
        .sorted(Comparator.comparingInt(Integer::parseInt))
        .toList();
  }

  private static Optional<String> extractVersionNumber(String filename) {
    Matcher matcher = Pattern.compile("V(\\d+)__").matcher(filename);
    return matcher.find() ? Optional.of(matcher.group(1)) : Optional.empty();
  }
}
