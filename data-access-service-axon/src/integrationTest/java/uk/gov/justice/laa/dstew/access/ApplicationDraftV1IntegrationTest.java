package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.axonframework.messaging.core.configuration.MessagingConfigurationDefaults.COMMAND_SEQUENCING_POLICY;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validApplicationContent;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.axonframework.common.configuration.ConfigurationEnhancer;
import org.axonframework.common.configuration.AxonConfiguration;
import java.util.function.Supplier;
import org.axonframework.messaging.commandhandling.annotation.Command;
import org.axonframework.messaging.commandhandling.annotation.CommandHandler;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.sequencing.NoOpSequencingPolicy;
import org.axonframework.messaging.core.sequencing.SequencingPolicy;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.axonframework.modelling.annotation.InjectEntity;
import org.axonframework.modelling.annotation.TargetEntityId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.stubbing.Answer;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.client.ResourceAccessException;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftReplacedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.command.application.handler.DeleteApplicationDraftDocumentV1CommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.SubmitApplicationDraftV1CommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.UpdateApplicationDraftCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.UpdateApplicationDraftDocumentTypeV1CommandHandler;
import uk.gov.justice.laa.dstew.access.eventcontent.EventContentStore;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadRepository;
import uk.gov.justice.laa.dstew.access.service.sds.SdsDeleteResult;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.service.sds.SdsUploadResult;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

@Testcontainers
@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {"feature.enable-dev-token=true"})
@AutoConfigureTestRestTemplate
@Import({
  TestJwtDecoderConfig.class,
  ApplicationDraftV1IntegrationTest.FixtureConfig.class,
  ApplicationDraftV1IntegrationTest.ConcurrentCommandsConfig.class
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApplicationDraftV1IntegrationTest {
  @TestConfiguration(proxyBeanMethods = false)
  static class ConcurrentCommandsConfig {

    @Bean
    ConfigurationEnhancer independentInstanceCommands() {
      return registry ->
          registry.registerComponent(
              SequencingPolicy.class,
              COMMAND_SEQUENCING_POLICY,
              c -> NoOpSequencingPolicy.INSTANCE);
    }
  }

  private static final String DRAFT_DELETE_OWNER = TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN;
  private static final byte[] DRAFT_DELETE_EVIDENCE_BYTES =
      "%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8);

  @Container @ServiceConnection
  static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

  @LocalServerPort private int port;
  @Autowired private TestRestTemplate restTemplate;
  @Autowired private ObjectMapper objectMapper;
  @Autowired private JdbcTemplate jdbcTemplate;
  @Autowired private EventContentStore eventContentStore;
  @Autowired private CommandGateway commandGateway;
  @Autowired private QueryGateway queryGateway;
  @Autowired private ApplicationDataStore applicationDataStore;
  @Autowired private AxonConfiguration axonConfiguration;
  @Autowired private ApplicationReadRepository applicationReadRepository;
  @MockitoBean private SdsService sdsService;
  @MockitoSpyBean private UpdateApplicationDraftCommandHandler updateHandler;
  @MockitoSpyBean private SubmitApplicationDraftV1CommandHandler submitHandler;
  @MockitoSpyBean private DeleteApplicationDraftDocumentV1CommandHandler deleteHandler;
  @MockitoSpyBean private ErrorReporter errorReporter;
  @MockitoSpyBean private UpdateApplicationDraftDocumentTypeV1CommandHandler documentTypeHandler;

  @Command
  record HistoricalDraftCommand(UUID id, String owner, String replacementOwner) {}

  @Command
  record HistoricalConflictingContentCommand(UUID id) {}

  @Command(routingKey = "applicationId")
  record DraftUploadWithoutSuffix(
      @TargetEntityId UUID applicationId, UUID documentId, Instant uploadedAt) {}

  static class FixtureHandler {
    @CommandHandler
    void handle(
        DraftUploadWithoutSuffix command,
        @InjectEntity(idProperty = "applicationId") ApplicationAggregate application,
        EventAppender events) {
      events.append(
          new ApplicationDocumentUploadedEvent(
              application.getApplicationId(),
              command.documentId(),
              "GATEWAY_EVIDENCE",
              command.uploadedAt(),
              (long) DRAFT_DELETE_EVIDENCE_BYTES.length,
              "application/pdf",
              "checksum",
              "CIVIL_APPLY",
              null,
              null,
              "evidence.PdF"));
    }

    @CommandHandler
    void handle(HistoricalDraftCommand command, EventAppender events) {
      Instant occurredAt = Instant.now();
      Map<String, Object> content = Map.of("incomplete", true);
      if (command.owner() == null || command.replacementOwner() == null) {
        events.append(
            new ApplicationDraftStartedEvent(
                command.id(),
                1,
                null,
                occurredAt,
                command.owner(),
                null,
                null,
                content,
                List.of()));
        return;
      }
      events.append(
          new ApplicationDraftCreatedEvent(
              command.id(),
              1,
              null,
              occurredAt,
              command.owner(),
              null,
              content,
              List.of(),
              Map.of()));
      events.append(
          new ApplicationDraftReplacedEvent(
              command.id(),
              occurredAt,
              1,
              command.replacementOwner(),
              null,
              Map.of("incomplete", true),
              List.of(),
              Map.of()));
    }

    @CommandHandler
    void handle(HistoricalConflictingContentCommand command, EventAppender events) {
      Map<String, Object> content =
          new java.util.HashMap<>(validApplicationContent(command.id(), UUID.randomUUID()));
      content.put(
          "provider", Map.of("officeCode", "3C003D", "contactEmail", "provider@example.com"));
      events.append(
          new ApplicationDraftCreatedEvent(
              command.id(),
              1,
              null,
              Instant.now(),
              "1A001B",
              "LAA-123",
              content,
              List.of(),
              Map.of()));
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
  void creationRequiresAnOfficeCode() {
    assertThat(
            restTemplate
                .postForEntity(
                    "http://localhost:" + port + "/api/v1/applications",
                    new HttpEntity<>(Map.of(), headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)),
                    String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    Map<String, Object> nullOwner = new java.util.HashMap<>();
    nullOwner.put("officeCode", null);
    assertThat(
            restTemplate
                .postForEntity(
                    "http://localhost:" + port + "/api/v1/applications",
                    new HttpEntity<>(nullOwner, headers(TestJwtDecoderConfig.BEARER_TOKEN)),
                    String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    for (String code : List.of("", "   ")) {
      assertThat(
              create(Map.of("officeCode", code), TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
          .isEqualTo(HttpStatus.BAD_REQUEST);
    }
  }

  @Test
  void creationStartsEmptyAndIgnoresObsoleteFields() throws Exception {
    UUID suppliedId = UUID.randomUUID();
    ResponseEntity<String> created =
        create(
            Map.of(
                "id",
                suppliedId.toString(),
                "laaReference",
                "LAA-OBSOLETE",
                "applicationContent",
                Map.of("incomplete", true),
                "potentialDuplicates",
                List.of(Map.of("laaReference", "LAA-DUPLICATE")),
                "stash",
                Map.of("step", "client")),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);

    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    JsonNode response = objectMapper.readTree(created.getBody());
    UUID generatedId = UUID.fromString(response.path("applicationId").asText());
    assertThat(generatedId).isNotEqualTo(suppliedId);
    assertThat(response.path("version").asLong()).isZero();
    assertThat(created.getHeaders().getLocation().getPath())
        .isEqualTo("/api/v1/applications/" + generatedId);

    ResponseEntity<String> read =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode draft = objectMapper.readTree(read.getBody());
    assertThat(draft.path("lifecycle").asText()).isEqualTo("DRAFT");
    assertThat(draft.path("applicationContent").isEmpty()).isTrue();
    assertThat(draft.path("laaReference").isMissingNode() || draft.path("laaReference").isNull())
        .isTrue();
    assertThat(draft.path("potentialDuplicates").isMissingNode()).isTrue();
    assertThat(draft.path("stash").path("step").asText()).isEqualTo("client");

    ResponseEntity<String> withoutStash =
        create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(withoutStash.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    JsonNode emptyDraft =
        objectMapper.readTree(
            get(withoutStash.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(emptyDraft.path("applicationContent").isEmpty()).isTrue();
    assertThat(emptyDraft.path("stash").isMissingNode() || emptyDraft.path("stash").isNull())
        .isTrue();
  }

  @Test
  void providerCannotCreateForAnotherOffice() {
    Integer count =
        jdbcTemplate.queryForObject(
            "SELECT count(*) FROM axon.domain_event_entry WHERE payload_type = 'access.ApplicationDraftCreated'",
            Integer.class);
    assertThat(
            create(Map.of("officeCode", "1A001B"), TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            create(Map.of("officeCode", "3C003D"), TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            create(Map.of("officeCode", "3C003D"), TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            create(Map.of("officeCode", "1A001B"), TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE payload_type = 'access.ApplicationDraftCreated'",
                Integer.class))
        .isEqualTo(count);
    assertThat(
            create(
                    Map.of("officeCode", "3C003D"),
                    TestJwtDecoderConfig.PROVIDER_WITHOUT_ROLE_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.CREATED);
  }

  @Test
  void obsoleteCreateContentIsIgnoredAndProviderConsistencyIsCheckedOnUpdate() throws Exception {
    ResponseEntity<String> created =
        create(
            Map.of("applicationContent", Map.of("provider", Map.of("officeCode", "3C003D"))),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("denied", true)),
                    TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(submit(id, 0, TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                id))
        .isEqualTo(1);
    assertThat(
            objectMapper
                .readTree(
                    get(
                            created.getHeaders().getLocation(),
                            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                        .getBody())
                .path("applicationContent")
                .isEmpty())
        .isTrue();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "applicationContent",
                        Map.of("provider", Map.of("officeCode", "3C003D"))),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("incomplete", true)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }

  @Test
  void draftOwnerControlsUpdatesAndCannotBeChanged() {
    ResponseEntity<String> created =
        create(Map.of("officeCode", "1A001B"), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("x", 1)),
                    TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "applicationContent",
                        Map.of("provider", Map.of("officeCode", "3C003D"))),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("x", 1)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
  }

  @Test
  void providerWithoutRawRoleCanWriteAndRetryButBothScopesCannotBypassOffice() {
    String provider = TestJwtDecoderConfig.PROVIDER_WITHOUT_ROLE_BEARER_TOKEN;
    ResponseEntity<String> created = create(Map.of("officeCode", "3C003D"), provider);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    Map<String, Object> content =
        new java.util.HashMap<>(validApplicationContent(UUID.randomUUID(), UUID.randomUUID()));
    content.put("provider", Map.of("officeCode", "3C003D", "contactEmail", "provider@example.com"));
    var replacement =
        Map.of("version", 0, "laaReference", "LAA-123", "applicationContent", content);
    for (String token :
        List.of(
            TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN,
            TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN,
            TestJwtDecoderConfig.BEARER_TOKEN)) {
      assertThat(update(id, replacement, token).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
      assertThat(submit(id, 0, token).getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    }
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                id))
        .isEqualTo(1);
    assertThat(update(id, replacement, provider).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 1, provider).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 1, TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(submit(id, 1, provider).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                Integer.class,
                id))
        .isEqualTo(3);
  }

  @Test
  void historicalReplacementCannotChangeOrInventTheOwner() {
    UUID id = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(id, "1A001B", "3C003D"));
    var replacement = Map.of("version", 1, "applicationContent", Map.of("saved", true));
    assertThat(
            update(id.toString(), replacement, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            update(id.toString(), replacement, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);

    UUID missing = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(missing, null, "1A001B"));
    assertThat(
            update(missing.toString(), replacement, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            submit(missing.toString(), 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            update(missing.toString(), replacement, TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
  }

  @Test
  void versionedEndpointsDoNotUpdateLegacyDraftWithoutOwner() {
    UUID id = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(id, null, null));
    var replacement =
        Map.of(
            "version",
            1,
            "status",
            "APPLICATION_SUBMITTED",
            "laaReference",
            "LAA-123",
            "applicationContent",
            validApplicationContent(id, UUID.randomUUID()));
    assertThat(
            update(id.toString(), replacement, TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(submit(id.toString(), 0, TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                    + " AND payload_type IN ('access.ApplicationDraftReplaced', 'access.ApplicationCreated')",
                Integer.class,
                id.toString()))
        .isZero();
  }

  @Test
  void submissionRejectsHistoricalContentConflictingWithRetainedOwner() {
    UUID id = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalConflictingContentCommand(id));
    assertThat(submit(id.toString(), 0, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                    + " AND payload_type = 'access.ApplicationCreated'",
                Integer.class,
                id.toString()))
        .isZero();
  }

  @Test
  void incompleteReplacementCanBeCorrectedAndSubmitted() {
    ResponseEntity<String> created =
        create(Map.of("officeCode", "1A001B"), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "applicationContent",
                        Map.of("submittedAt", "invalid"),
                        "laaReference",
                        "LAA-123",
                        "stash",
                        Map.of("draftOnly", "keep")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    JsonNode draft =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(draft.path("applicationContent").path("submittedAt").asText()).isEqualTo("invalid");
    assertThat(draft.path("stash").path("draftOnly").asText()).isEqualTo("keep");
    assertThat(draft.path("version").asLong()).isEqualTo(1);

    Map<String, Object> valid = validApplicationContent(UUID.randomUUID(), UUID.randomUUID());
    assertThat(
            update(
                    id,
                    Map.of("version", 1, "applicationContent", valid),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 2, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        2,
                        "applicationContent",
                        valid,
                        "laaReference",
                        "LAA-123",
                        "stash",
                        Map.of("draftOnly", "remove on submit")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 2, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(submit(id, 3, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    assertThat(get(created.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN).getBody())
        .doesNotContain("draftOnly", "remove on submit");
  }

  @Test
  void validDraftCanBeSubmittedAndRetriedWithoutStash() {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("errors", "temporary")),
            TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID()),
                        "stash",
                        Map.of("errors", "temporary update")),
                    TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    String url = "http://localhost:" + port + "/api/v1/applications/" + id + "/submit";
    HttpEntity<Map<String, Object>> request =
        new HttpEntity<>(
            Map.of("version", 1), headers(TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN));
    ResponseEntity<String> firstSubmission = restTemplate.postForEntity(url, request, String.class);
    assertThat(firstSubmission.getStatusCode()).isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    assertThat(firstSubmission.getHeaders().getLocation())
        .isEqualTo(created.getHeaders().getLocation());
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    ResponseEntity<String> retriedSubmission =
        restTemplate.postForEntity(url, request, String.class);
    assertThat(retriedSubmission.getStatusCode()).isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    assertThat(retriedSubmission.getHeaders().getLocation())
        .isEqualTo(created.getHeaders().getLocation());
    ResponseEntity<String> readSubmitted =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.BEARER_TOKEN);
    assertThat(readSubmitted.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode submitted = objectMapper.readTree(readSubmitted.getBody());
    assertThat(submitted.path("lifecycle").asText()).isEqualTo("SUBMITTED");
    assertThat(submitted.path("status").asText()).isEqualTo("APPLICATION_SUBMITTED");
    assertThat(submitted.path("version").asLong()).isEqualTo(1);
    assertThat(submitted.toString()).doesNotContain("temporary", "stash");
    assertThat(
            update(
                    id,
                    Map.of("version", 1, "applicationContent", Map.of("changed", true)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(submit(id, 1, TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(submit(id, 0, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                    + " AND payload_type = 'access.ApplicationCreated'",
                Integer.class,
                id))
        .isEqualTo(1);
  }

  @Test
  void invalidAndUnauthorisedSubmissionsLeaveTheDraftUnchanged() {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("errors", "keep")), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    ResponseEntity<String> invalid = submit(id, 0, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(invalid.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(invalid.getBody()).contains("submittedAt");
    JsonNode draft =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(draft.path("stash").path("errors").asText()).isEqualTo("keep");
    assertThat(draft.path("version").asLong()).isZero();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID()),
                        "stash",
                        Map.of("errors", "keep")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 0, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(
            objectMapper
                .readTree(
                    get(
                            created.getHeaders().getLocation(),
                            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                        .getBody())
                .path("stash")
                .path("errors")
                .asText())
        .isEqualTo("keep");
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void concurrentUpdatePreventsSubmissionOfUnseenContent() throws Exception {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID()),
                        "stash",
                        Map.of("errors", "keep")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    CountDownLatch loaded = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger attempts = new AtomicInteger();
    doAnswer(
            invocation -> {
              if (attempts.incrementAndGet() == 1) {
                loaded.countDown();
                assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
              }
              return invocation.callRealMethod();
            })
        .when(submitHandler)
        .handle(any(), any(), any(), any(), any(), any(), any());
    var executor = Executors.newSingleThreadExecutor();
    try {
      var submission =
          CompletableFuture.supplyAsync(
              () -> submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN), executor);
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(
              update(
                      id,
                      Map.of("version", 1, "applicationContent", Map.of("new", true)),
                      TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                  .getStatusCode())
          .isEqualTo(HttpStatus.OK);
      release.countDown();
      assertThat(submission.get(30, TimeUnit.SECONDS).getStatusCode())
          .isEqualTo(HttpStatus.CONFLICT);
      JsonNode draft =
          objectMapper.readTree(
              get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                  .getBody());
      assertThat(draft.path("applicationContent").path("new").asBoolean()).isTrue();
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM axon.application_data WHERE application_id = ?",
                  Integer.class,
                  UUID.fromString(id)))
          .isZero();
    } finally {
      release.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void concurrentSubmissionPreventsUpdateOfSubmittedDraft() throws Exception {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID()),
                        "stash",
                        Map.of("errors", "keep")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    CountDownLatch loaded = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger attempts = new AtomicInteger();
    doAnswer(
            invocation -> {
              if (attempts.incrementAndGet() == 1) {
                loaded.countDown();
                assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
              }
              return invocation.callRealMethod();
            })
        .when(updateHandler)
        .handle(any(), any(), any(), any());
    var executor = Executors.newSingleThreadExecutor();
    try {
      var update =
          CompletableFuture.supplyAsync(
              () ->
                  update(
                      id,
                      Map.of("version", 1, "applicationContent", Map.of("new", true)),
                      TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN),
              executor);
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
          .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
      release.countDown();
      assertThat(update.get(30, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
      assertThat(
              get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                  .getBody())
          .doesNotContain("\"new\"");
    } finally {
      release.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void failedSubmissionRollsBackDataAndEventContent() {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("errors", "keep")), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID()),
                        "stash",
                        Map.of("errors", "keep")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    jdbcTemplate.execute(
        """
        CREATE FUNCTION axon.reject_draft_submit() RETURNS trigger AS $$
        BEGIN
          IF NEW.aggregate_identifier = '%s' AND NEW.payload_type = 'access.ApplicationCreated' THEN
            RAISE EXCEPTION 'forced failure';
          END IF;
          RETURN NEW;
        END;
        $$ LANGUAGE plpgsql
        """
            .formatted(id));
    jdbcTemplate.execute(
        """
        CREATE TRIGGER reject_draft_submit BEFORE INSERT ON axon.domain_event_entry
        FOR EACH ROW EXECUTE FUNCTION axon.reject_draft_submit()
        """);
    try {
      assertThat(
              submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                  .getStatusCode()
                  .is5xxServerError())
          .isTrue();
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM axon.application_data WHERE application_id = ?",
                  Integer.class,
                  UUID.fromString(id)))
          .isZero();
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
                  Integer.class,
                  id))
          .isEqualTo(2);
      assertThat(
              objectMapper
                  .readTree(
                      get(
                              created.getHeaders().getLocation(),
                              TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                          .getBody())
                  .path("stash")
                  .path("errors")
                  .asText())
          .isEqualTo("keep");
    } finally {
      jdbcTemplate.execute("DROP TRIGGER IF EXISTS reject_draft_submit ON axon.domain_event_entry");
      jdbcTemplate.execute("DROP FUNCTION IF EXISTS axon.reject_draft_submit()");
    }
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
  }

  @Test
  void submittedDraftRetainsRetryFactsAfterDraftContentIsErased() {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("errors", "secret")),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID())),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    Map<String, Object> started =
        jdbcTemplate.queryForMap(
            "SELECT e.event_identifier, convert_from(e.payload, 'UTF8') AS payload, c.content::text AS content"
                + " FROM axon.domain_event_entry e JOIN axon.event_content c ON c.event_id = e.event_identifier"
                + " WHERE e.aggregate_identifier = ? AND e.payload_type = 'access.ApplicationDraftCreated'",
            id);
    assertThat(started.get("payload").toString()).contains("1A001B").doesNotContain("secret");
    assertThat(started.get("content").toString()).contains("secret");
    eventContentStore.erase(List.of((String) started.get("event_identifier")));
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    assertThat(submit(id, 0, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                    + " AND payload_type = 'access.ApplicationCreated'",
                Integer.class,
                id))
        .isEqualTo(1);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT convert_from(payload, 'UTF8') FROM axon.domain_event_entry WHERE event_identifier = ?",
                String.class,
                started.get("event_identifier")))
        .contains(id);
  }

  @Test
  void draftCreatedWithoutContentCanBeReadAndUpdated() {
    ResponseEntity<String> created =
        create(Map.of("officeCode", "1A001B"), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);

    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    JsonNode saved = objectMapper.readTree(created.getBody());
    String id = saved.path("applicationId").asText();
    ResponseEntity<String> read =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(objectMapper.readTree(read.getBody()).path("applicationContent").isEmpty()).isTrue();

    ResponseEntity<String> updated =
        update(
            id,
            Map.of("version", 0, "applicationContent", Map.of("incomplete", true)),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(
            objectMapper
                .readTree(
                    get(
                            created.getHeaders().getLocation(),
                            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                        .getBody())
                .path("applicationContent")
                .path("incomplete")
                .asBoolean())
        .isTrue();
  }

  @Test
  void emptyDraftCanBeReadImmediatelyUsingLocation() throws Exception {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("errors", Map.of("name", "required"))),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);

    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    JsonNode saved = objectMapper.readTree(created.getBody());
    assertThat(saved.path("version").asLong()).isZero();
    assertThat(created.getHeaders().getLocation().getPath())
        .isEqualTo("/api/v1/applications/" + saved.path("applicationId").asText());
    ResponseEntity<String> read =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    JsonNode draft = objectMapper.readTree(read.getBody());
    assertThat(draft.path("lifecycle").asText()).isEqualTo("DRAFT");
    assertThat(draft.path("applicationId").asText())
        .isEqualTo(saved.path("applicationId").asText());
    assertThat(draft.path("version").asLong()).isZero();
    assertThat(draft.path("applicationContent").isEmpty()).isTrue();
    assertThat(draft.path("stash").path("errors").path("name").asText()).isEqualTo("required");
  }

  @Test
  void updateReplacesContentAndStashAndIsImmediatelyReadable() {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("oldError", true)), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    ResponseEntity<String> updated =
        update(
            id,
            Map.of(
                "version", 0,
                "applicationContent", Map.of("provider", Map.of("officeCode", "1A001B")),
                "stash", Map.of("newError", "required")),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(updated.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(objectMapper.readTree(updated.getBody()).path("version").asLong()).isEqualTo(1);
    JsonNode draft =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(draft.path("version").asLong()).isEqualTo(1);
    assertThat(draft.path("applicationContent").path("provider").path("officeCode").asText())
        .isEqualTo("1A001B");
    assertThat(draft.path("applicationContent").has("old")).isFalse();
    assertThat(draft.path("stash").path("newError").asText()).isEqualTo("required");
    assertThat(draft.path("stash").has("oldError")).isFalse();
  }

  @Test
  void updateRejectsUnauthorizedAndStaleWritesWithoutChangingTheDraft() {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    var first = Map.<String, Object>of("version", 0, "applicationContent", Map.of("value", 1));
    var stale = Map.<String, Object>of("version", 0, "applicationContent", Map.of("value", 2));
    assertThat(update(id, first, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
    assertThat(update(id, first, TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(update(id, first, TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(update(id, first, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(update(id, stale, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    JsonNode draft =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(draft.path("version").asLong()).isEqualTo(1);
    assertThat(draft.path("applicationContent").path("value").asInt()).isEqualTo(1);
    assertThat(
            update(
                    id,
                    Map.of("version", 1, "applicationContent", Map.of("value", 3)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    JsonNode latest =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(latest.path("version").asLong()).isEqualTo(2);
    assertThat(latest.path("applicationContent").path("value").asInt()).isEqualTo(3);
  }

  @Test
  void competingUpdatesCannotBothSucceed() throws Exception {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    CountDownLatch loaded = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger attempts = new AtomicInteger();
    doAnswer(
            invocation -> {
              if (attempts.incrementAndGet() == 1) {
                loaded.countDown();
                assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
              }
              return invocation.callRealMethod();
            })
        .when(updateHandler)
        .handle(any(), any(), any(), any());
    var executor = Executors.newSingleThreadExecutor();
    try {
      var first =
          CompletableFuture.supplyAsync(
              () -> {
                return update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("value", 1)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
              },
              executor);
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      var second =
          update(
              id,
              Map.of("version", 0, "applicationContent", Map.of("value", 2)),
              TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
      assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
      release.countDown();
      assertThat(first.get(30, TimeUnit.SECONDS).getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
      assertThat(attempts.get()).isEqualTo(3);
      JsonNode draft =
          objectMapper.readTree(
              get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                  .getBody());
      assertThat(draft.path("version").asLong()).isEqualTo(1);
      assertThat(draft.path("applicationContent").path("value").asInt()).isEqualTo(2);
    } finally {
      release.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  @Test
  void erasedReplacementDoesNotRevealEarlierContent() {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("oldSecret", true)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        1,
                        "applicationContent",
                        Map.of("newSecret", true),
                        "stash",
                        Map.of("errorSecret", true)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    Map<String, Object> row =
        jdbcTemplate.queryForMap(
            "SELECT e.event_identifier, convert_from(e.payload, 'UTF8') AS payload, c.content::text AS content"
                + " FROM axon.domain_event_entry e JOIN axon.event_content c ON c.event_id = e.event_identifier"
                + " WHERE e.aggregate_identifier = ? AND e.payload_type = 'access.ApplicationDraftReplaced'"
                + " ORDER BY e.sequence_number DESC LIMIT 1",
            id);
    assertThat(row.get("payload").toString())
        .contains(id, "applicationVersion")
        .doesNotContain("status", "newSecret", "errorSecret");
    assertThat(row.get("content").toString()).contains("newSecret", "errorSecret");
    eventContentStore.erase(List.of((String) row.get("event_identifier")));
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(
            update(
                    id,
                    Map.of("version", 1, "applicationContent", Map.of()),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT convert_from(payload, 'UTF8') FROM axon.domain_event_entry WHERE event_identifier = ?",
                String.class,
                row.get("event_identifier")))
        .contains(id, "applicationVersion");
  }

  @Test
  void failedEventAppendRollsBackReplacementContent() {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("original", true)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    jdbcTemplate.execute(
        """
        CREATE FUNCTION axon.reject_draft_replacement() RETURNS trigger AS $$
        BEGIN
          IF NEW.aggregate_identifier = '%s' AND NEW.payload_type = 'access.ApplicationDraftReplaced' THEN
            RAISE EXCEPTION 'forced failure';
          END IF;
          RETURN NEW;
        END;
        $$ LANGUAGE plpgsql
        """
            .formatted(id));
    jdbcTemplate.execute(
        """
        CREATE TRIGGER reject_draft_replacement BEFORE INSERT ON axon.domain_event_entry
        FOR EACH ROW EXECUTE FUNCTION axon.reject_draft_replacement()
        """);
    try {
      assertThat(
              update(
                      id,
                      Map.of("version", 1, "applicationContent", Map.of("rollbackMarker", true)),
                      TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                  .getStatusCode())
          .isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
      assertThat(
              jdbcTemplate.queryForObject(
                  "SELECT count(*) FROM axon.event_content WHERE content::text LIKE '%rollbackMarker%'",
                  Integer.class))
          .isZero();
      JsonNode draft =
          objectMapper.readTree(
              get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                  .getBody());
      assertThat(draft.path("version").asLong()).isEqualTo(1);
      assertThat(draft.path("applicationContent").path("original").asBoolean()).isTrue();
    } finally {
      jdbcTemplate.execute(
          "DROP TRIGGER IF EXISTS reject_draft_replacement ON axon.domain_event_entry");
      jdbcTemplate.execute("DROP FUNCTION IF EXISTS axon.reject_draft_replacement()");
    }
  }

  @ParameterizedTest
  @CsvSource({"evidence.PDF, available", "evidence.pdf, missing", "evidence.PdF, unavailable"})
  void replacementAndSubmissionPreserveDocumentHandoffWithoutSds(
      String filename, String storageState) {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    byte[] content = "%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8);
    body.add(
        "file",
        new ByteArrayResource(content) {
          @Override
          public String getFilename() {
            return filename;
          }
        });
    body.add("documentType", "GATEWAY_EVIDENCE");
    HttpHeaders multipart =
        headers(TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN);
    multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
    String documentsUrl = "http://localhost:" + port + "/api/v0/applications/" + id + "/documents";
    ResponseEntity<String> upload =
        restTemplate.postForEntity(documentsUrl, new HttpEntity<>(body, multipart), String.class);
    assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    UUID documentId =
        UUID.fromString(objectMapper.readTree(upload.getBody()).path("documentId").asText());
    String suffix = filename.substring(filename.lastIndexOf('.'));
    when(sdsService.getEvidenceFile(UUID.fromString(id), documentId, documentId + suffix))
        .thenReturn(new ByteArrayResource(content));
    ObjectNode applicationContent =
        objectMapper.valueToTree(validApplicationContent(UUID.randomUUID(), UUID.randomUUID()));
    ((ObjectNode) applicationContent.path("client").path("addresses").get(0))
        .put("city", "Lake Modestashire");
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        applicationContent,
                        "stash",
                        Map.of("errors", "temporary document error")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 0, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              ResponseEntity<byte[]> download =
                  restTemplate.exchange(
                      documentsUrl + "/" + documentId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)),
                      byte[].class);
              assertThat(download.getStatusCode()).isEqualTo(HttpStatus.OK);
              assertThat(download.getHeaders().getContentDisposition().getFilename())
                  .isEqualTo(filename);
            });
    Map<String, Object> uploadEvent =
        jdbcTemplate.queryForMap(
            "SELECT e.event_identifier, convert_from(e.payload, 'UTF8') AS payload,"
                + " c.content::text AS content FROM axon.domain_event_entry e"
                + " JOIN axon.event_content c ON c.event_id = e.event_identifier"
                + " WHERE e.aggregate_identifier = ? AND e.payload_type = 'access.ApplicationDocumentUploaded'",
            id);
    assertThat(uploadEvent.get("payload").toString())
        .contains(documentId.toString())
        .doesNotContain(filename, "originalFilename", "fileSuffix");
    assertThat(uploadEvent.get("content").toString()).contains(filename, suffix);
    if ("missing".equals(storageState)) {
      when(sdsService.getEvidenceFile(UUID.fromString(id), documentId, documentId + suffix))
          .thenThrow(new ResourceNotFoundException("File not found"));
    } else if ("unavailable".equals(storageState)) {
      when(sdsService.getEvidenceFile(UUID.fromString(id), documentId, documentId + suffix))
          .thenThrow(new ResourceAccessException("SDS unavailable"));
    }
    clearInvocations(sdsService);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    eventContentStore.erase(
        jdbcTemplate.queryForList(
            "SELECT event_identifier FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                + " AND payload_type IN ('access.ApplicationDraftCreated', 'access.ApplicationDraftReplaced')",
            String.class,
            id));
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);
    verifyNoInteractions(sdsService);
    assertThat(
            update(
                    id,
                    Map.of("version", 1, "applicationContent", Map.of("changed", true)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.CONFLICT);
    assertThat(applicationDataStore.get(UUID.fromString(id), 0L).documentFilenames())
        .containsExactly(Map.entry(documentId, filename));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                    + " AND payload_type = 'access.ApplicationCreated'",
                Integer.class,
                id))
        .isEqualTo(1);
    String response =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
            .getBody();
    JsonNode submitted = objectMapper.readTree(response);
    assertThat(submitted.has("stash")).isFalse();
    assertThat(submitted.path("client").path("addresses").get(0).path("city").asText())
        .isEqualTo("Lake Modestashire");
    assertThat(response).doesNotContain("temporary document error");
    assertThat(
            queryGateway
                .query(
                    new FindDraftDocumentQuery(UUID.fromString(id), documentId),
                    DraftDocumentResult.class)
                .join())
        .isEqualTo(new DraftDocumentResult(false, null));
    assertThat(
            restTemplate
                .exchange(
                    documentsUrl + "/" + documentId,
                    HttpMethod.GET,
                    new HttpEntity<>(headers(TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN)),
                    byte[].class)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              ResponseEntity<byte[]> download =
                  restTemplate.exchange(
                      documentsUrl + "/" + documentId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)),
                      byte[].class);
              assertThat(download.getStatusCode())
                  .isEqualTo(
                      switch (storageState) {
                        case "missing" -> HttpStatus.NOT_FOUND;
                        case "unavailable" -> HttpStatus.INTERNAL_SERVER_ERROR;
                        default -> HttpStatus.OK;
                      });
              if ("available".equals(storageState)) {
                assertThat(download.getHeaders().getContentDisposition().getFilename())
                    .isEqualTo(filename);
                assertThat(download.getBody()).containsExactly(content);
              }
              assertThat(
                      jdbcTemplate.queryForObject(
                          "SELECT uploaded_documents::text FROM axon.application_current_state"
                              + " WHERE application_id = ?",
                          String.class,
                          UUID.fromString(id)))
                  .doesNotContain(filename, "originalFilename");
            });
    eventContentStore.erase(List.of((String) uploadEvent.get("event_identifier")));
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT content::text FROM axon.event_content WHERE event_id = ?",
                String.class,
                uploadEvent.get("event_identifier")))
        .isEqualTo("{}");
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT convert_from(payload, 'UTF8') FROM axon.domain_event_entry"
                    + " WHERE event_identifier = ?",
                String.class,
                uploadEvent.get("event_identifier")))
        .isEqualTo(uploadEvent.get("payload"));
  }

  @Test
  void draftV1ReadReturnsActiveUploadedDocumentsWithFilenamesImmediatelyAfterUpload()
      throws Exception {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

    JsonNode initialDraft =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(initialDraft.path("lifecycle").asText()).isEqualTo("DRAFT");
    assertThat(initialDraft.path("uploadedDocuments").isArray()).isTrue();
    assertThat(initialDraft.path("uploadedDocuments")).isEmpty();

    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "draft-checksum"));
    byte[] content = "%PDF-1.4\nevidence".getBytes(StandardCharsets.UTF_8);
    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add(
        "file",
        new ByteArrayResource(content) {
          @Override
          public String getFilename() {
            return "bank-statement.pdf";
          }
        });
    body.add("documentType", "GATEWAY_EVIDENCE");
    HttpHeaders multipart = headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    ResponseEntity<String> upload =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/applications/" + id + "/documents",
            new HttpEntity<>(body, multipart),
            String.class);
    assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    String documentId = objectMapper.readTree(upload.getBody()).path("documentId").asText();

    ResponseEntity<String> readAfterUpload =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(readAfterUpload.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode draftAfterUpload = objectMapper.readTree(readAfterUpload.getBody());
    assertThat(draftAfterUpload.path("lifecycle").asText()).isEqualTo("DRAFT");
    JsonNode uploadedDocuments = draftAfterUpload.path("uploadedDocuments");
    assertThat(uploadedDocuments.isArray()).isTrue();
    assertThat(uploadedDocuments).hasSize(1);
    JsonNode doc = uploadedDocuments.get(0);
    assertThat(doc.path("documentId").asText()).isEqualTo(documentId);
    assertThat(doc.path("documentType").asText()).isEqualTo("GATEWAY_EVIDENCE");
    assertThat(doc.path("fileName").asText()).isEqualTo("bank-statement.pdf");
    assertThat(doc.path("size").asLong()).isEqualTo(content.length);
    assertThat(doc.path("contentType").asText()).isEqualTo("application/pdf");
    assertThat(doc.path("checksum").asText()).isEqualTo("draft-checksum");
    assertThat(doc.path("sourceService").asText()).isEqualTo("CIVIL_APPLY");
    assertThat(doc.path("uploadedAt").asText()).isNotBlank();

    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("step", "documents")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    JsonNode draftAfterUpdate =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(draftAfterUpdate.path("uploadedDocuments")).hasSize(1);
    assertThat(draftAfterUpdate.path("uploadedDocuments").get(0).path("documentId").asText())
        .isEqualTo(documentId);
    assertThat(draftAfterUpdate.path("uploadedDocuments").get(0).path("fileName").asText())
        .isEqualTo("bank-statement.pdf");

    eventContentStore.erase(
        jdbcTemplate.queryForList(
            "SELECT event_identifier FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                + " AND payload_type = 'access.ApplicationDocumentUploaded'",
            String.class,
            id));
    JsonNode draftAfterUploadContentErased =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(draftAfterUploadContentErased.path("uploadedDocuments")).hasSize(1);
    assertThat(
            draftAfterUploadContentErased
                .path("uploadedDocuments")
                .get(0)
                .path("documentId")
                .asText())
        .isEqualTo(documentId);
    assertThat(
            draftAfterUploadContentErased
                    .path("uploadedDocuments")
                    .get(0)
                    .path("fileName")
                    .isMissingNode()
                || draftAfterUploadContentErased
                    .path("uploadedDocuments")
                    .get(0)
                    .path("fileName")
                    .isNull())
        .isTrue();
  }

  @Test
  void repeatingCreateGeneratesAnotherDraft() {
    Map<String, Object> body = Map.of();
    ResponseEntity<String> first = create(body, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    ResponseEntity<String> second = create(body, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(first.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(second.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(objectMapper.readTree(first.getBody()).path("applicationId").asText())
        .isNotEqualTo(objectMapper.readTree(second.getBody()).path("applicationId").asText());
    assertThat(
            get(first.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(
            get(second.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }

  @Test
  void versionedDraftDetailDownloadAndSaveAgreeOnProviderOfficeEntitlement() {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add(
        "file",
        new ByteArrayResource("%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8)) {
          @Override
          public String getFilename() {
            return "evidence.PDF";
          }
        });
    body.add("documentType", "GATEWAY_EVIDENCE");
    HttpHeaders multipart = headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    String documentsUrl = "http://localhost:" + port + "/api/v0/applications/" + id + "/documents";
    ResponseEntity<String> upload =
        restTemplate.postForEntity(documentsUrl, new HttpEntity<>(body, multipart), String.class);
    assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    UUID documentId =
        UUID.fromString(objectMapper.readTree(upload.getBody()).path("documentId").asText());
    when(sdsService.getEvidenceFile(UUID.fromString(id), documentId, documentId + ".PDF"))
        .thenReturn(new ByteArrayResource("%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8)));
    clearInvocations(sdsService);
    URI draftUri = created.getHeaders().getLocation();
    var draftUpdate = Map.of("version", 0, "applicationContent", Map.of("incomplete", true));

    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN,
            TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_A_USER_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_C_BOTH_SCOPES_BEARER_TOKEN)) {
      assertThat(get(draftUri, token).getStatusCode()).as(token).isEqualTo(HttpStatus.NOT_FOUND);
      assertThat(update(id, draftUpdate, token).getStatusCode())
          .as(token)
          .isEqualTo(HttpStatus.FORBIDDEN);
      ResponseEntity<byte[]> download =
          restTemplate.exchange(
              documentsUrl + "/" + documentId,
              HttpMethod.GET,
              new HttpEntity<>(headers(token)),
              byte[].class);
      assertThat(download.getStatusCode()).as(token).isEqualTo(HttpStatus.NOT_FOUND);
      verifyNoInteractions(sdsService);
    }
    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN,
            TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN,
            TestJwtDecoderConfig.PADDED_OFFICE_A_BEARER_TOKEN)) {
      ResponseEntity<byte[]> download =
          restTemplate.exchange(
              documentsUrl + "/" + documentId,
              HttpMethod.GET,
              new HttpEntity<>(headers(token)),
              byte[].class);
      assertThat(download.getStatusCode()).as(token).isEqualTo(HttpStatus.OK);
      assertThat(download.getBody())
          .containsExactly("%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8));
    }
    String paddedOfficeToken = TestJwtDecoderConfig.PADDED_OFFICE_A_BEARER_TOKEN;
    assertThat(get(draftUri, paddedOfficeToken).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(update(id, draftUpdate, paddedOfficeToken).getStatusCode()).isEqualTo(HttpStatus.OK);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"1A001B", " 1A001B "})
  void legacyDraftEvidenceRequiresRecordedMatchingOffice(String officeCode) {
    UUID id = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(id, officeCode, null));
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    byte[] content = "%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8);
    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add(
        "file",
        new ByteArrayResource(content) {
          @Override
          public String getFilename() {
            return "evidence.PDF";
          }
        });
    body.add("documentType", "GATEWAY_EVIDENCE");
    HttpHeaders multipart =
        headers(TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN);
    multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
    String documentsUrl = "http://localhost:" + port + "/api/v0/applications/" + id + "/documents";
    ResponseEntity<String> upload =
        restTemplate.postForEntity(documentsUrl, new HttpEntity<>(body, multipart), String.class);
    if (officeCode == null) {
      assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
      verifyNoInteractions(sdsService);
      return;
    }
    assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    UUID documentId =
        UUID.fromString(objectMapper.readTree(upload.getBody()).path("documentId").asText());
    when(sdsService.getEvidenceFile(id, documentId, documentId + ".PDF"))
        .thenReturn(new ByteArrayResource(content));
    clearInvocations(sdsService);
    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_A_USER_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_C_BOTH_SCOPES_BEARER_TOKEN,
            TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN)) {
      assertThat(
              restTemplate
                  .exchange(
                      documentsUrl + "/" + documentId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers(token)),
                      byte[].class)
                  .getStatusCode())
          .isEqualTo(HttpStatus.NOT_FOUND);
      verifyNoInteractions(sdsService);
    }
    ResponseEntity<byte[]> download =
        restTemplate.exchange(
            documentsUrl + "/" + documentId,
            HttpMethod.GET,
            new HttpEntity<>(
                headers(TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN)),
            byte[].class);
    assertThat(download.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(download.getBody()).containsExactly(content);
  }

  @Test
  void draftDocumentsRestrictDelegatedReadsAndRetainEndpointChecks() {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    String documentsUrl = "http://localhost:" + port + "/api/v0/applications/" + id + "/documents";
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    byte[] content = "%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8);
    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add(
        "file",
        new ByteArrayResource(content) {
          @Override
          public String getFilename() {
            return "evidence.PDF";
          }
        });
    body.add("documentType", "GATEWAY_EVIDENCE");

    HttpHeaders multipart =
        headers(TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN);
    multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
    ResponseEntity<String> upload =
        restTemplate.postForEntity(documentsUrl, new HttpEntity<>(body, multipart), String.class);
    assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    UUID documentId =
        UUID.fromString(objectMapper.readTree(upload.getBody()).path("documentId").asText());
    when(sdsService.getEvidenceFile(UUID.fromString(id), documentId, documentId + ".PDF"))
        .thenReturn(new ByteArrayResource(content));
    clearInvocations(sdsService);

    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_A_USER_BEARER_TOKEN,
            TestJwtDecoderConfig.DELEGATED_WITHOUT_ROLE_BEARER_TOKEN,
            TestJwtDecoderConfig.BEARER_TOKEN)) {
      assertThat(
              restTemplate
                  .exchange(
                      documentsUrl + "/" + documentId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers(token)),
                      byte[].class)
                  .getStatusCode())
          .isEqualTo(HttpStatus.NOT_FOUND);
      verifyNoInteractions(sdsService);
    }
    for (String token :
        List.of(
            TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN,
            TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN)) {
      assertThat(
              restTemplate
                  .exchange(
                      documentsUrl + "/" + documentId,
                      HttpMethod.GET,
                      new HttpEntity<>(headers(token)),
                      byte[].class)
                  .getStatusCode())
          .isEqualTo(HttpStatus.FORBIDDEN);
      verifyNoInteractions(sdsService);
    }
  }

  @Test
  void draftEvidenceUploadsRequireMatchingProviderEntitlementBeforeSdsStorage() {
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    String documentsUrl = "http://localhost:" + port + "/api/v0/applications/" + id + "/documents";
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    int eventsBefore = eventCount(id);

    ResponseEntity<String> matchingOffice =
        uploadEvidence(
            documentsUrl, TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN);
    assertThat(matchingOffice.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(eventCount(id)).isEqualTo(eventsBefore + 1);
    verify(sdsService).saveEvidenceFile(any(), any(), any());

    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_A_USER_BEARER_TOKEN,
            TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN)) {
      clearInvocations(sdsService);
      int eventsBeforeDeniedUpload = eventCount(id);
      ResponseEntity<String> denied = uploadEvidence(documentsUrl, token);
      assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
      assertThat(eventCount(id)).isEqualTo(eventsBeforeDeniedUpload);
      verify(sdsService, never()).saveEvidenceFile(any(), any(), any());
    }

    clearInvocations(sdsService);
    ResponseEntity<String> dualScope =
        uploadEvidence(documentsUrl, TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN);
    assertThat(dualScope.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    verify(sdsService).saveEvidenceFile(any(), any(), any());
  }

  @Test
  void legacyDraftWithoutRecordedOwnerCannotUploadEvidence() {
    UUID applicationId = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(applicationId, null, null));
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    clearInvocations(sdsService);
    int eventsBefore = eventCount(applicationId.toString());

    ResponseEntity<String> denied =
        uploadEvidence(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/documents",
            TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN);

    assertThat(denied.getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(eventCount(applicationId.toString())).isEqualTo(eventsBefore);
    verifyNoInteractions(sdsService);
  }

  @Test
  void correctingDocumentTypeIsImmediatelyVisibleWithoutChangingTheFileOrDraftVersion() {
    String owner = TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN;
    var created = create(Map.of(), owner);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    String documentId = uploadDraftEvidence(id);
    clearInvocations(sdsService);

    var changed = patchDocumentType(id, documentId, Map.of("documentType", "COURT_ORDER"), owner);

    assertThat(changed.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(objectMapper.readTree(changed.getBody()))
        .isEqualTo(
            objectMapper.valueToTree(
                Map.of("documentId", documentId, "documentType", "COURT_ORDER")));
    verifyNoInteractions(sdsService);
    var download = downloadDraftEvidence(id, documentId, owner);
    assertThat(download.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(download.getHeaders().getFirst("X-Document-Type")).isEqualTo("COURT_ORDER");
    assertThat(download.getHeaders().getContentDisposition().getFilename())
        .isEqualTo("evidence.PDF");
    assertThat(download.getBody())
        .containsExactly("%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8));
    assertThat(
            objectMapper
                .readTree(get(created.getHeaders().getLocation(), owner).getBody())
                .path("version")
                .asLong())
        .isZero();

    Map<String, Object> typeEvent =
        jdbcTemplate.queryForMap(
            "SELECT e.event_identifier, convert_from(e.payload, 'UTF8') AS payload,"
                + " c.content::text AS content FROM axon.domain_event_entry e"
                + " JOIN axon.event_content c ON c.event_id = e.event_identifier"
                + " WHERE e.aggregate_identifier = ?"
                + " AND e.payload_type = 'access.ApplicationDraftDocumentTypeUpdated'",
            id);
    assertThat(typeEvent.get("payload").toString())
        .contains(documentId)
        .doesNotContain("documentType", "COURT_ORDER", "filename", "evidence.PDF");
    assertThat(objectMapper.readTree(typeEvent.get("content").toString()))
        .isEqualTo(objectMapper.valueToTree(Map.of("documentType", "COURT_ORDER")));
    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () ->
                assertThat(
                        jdbcTemplate.queryForObject(
                            "SELECT uploaded_documents::text FROM axon.application_current_state"
                                + " WHERE application_id = ?",
                            String.class,
                            UUID.fromString(id)))
                    .contains("COURT_ORDER", documentId)
                    .doesNotContain("filename", "evidence.PDF"));

    final int eventsBeforeRetry = eventCount(id);
    final String modifiedAt = projectedModifiedAt(id);
    clearInvocations(sdsService);
    var unchanged = patchDocumentType(id, documentId, Map.of("documentType", "COURT_ORDER"), owner);
    assertThat(unchanged.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(unchanged.getBody()).isEqualTo(changed.getBody());
    assertThat(eventCount(id)).isEqualTo(eventsBeforeRetry);
    assertThat(projectedModifiedAt(id)).isEqualTo(modifiedAt);
    verifyNoInteractions(sdsService);

    eventContentStore.erase(List.of(typeEvent.get("event_identifier").toString()));
    var erased = downloadDraftEvidence(id, documentId, owner);
    assertThat(erased.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(erased.getHeaders().getFirst("X-Document-Type")).isNull();

    UUID applicationId = UUID.fromString(id);
    resetDocumentProjections(applicationId);
    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> {
              var projected = applicationReadRepository.findById(applicationId);
              assertThat(projected).isPresent();
              assertThat(projected.orElseThrow().getUploadedDocuments())
                  .singleElement()
                  .satisfies(
                      document -> {
                        assertThat(document.documentId().toString()).isEqualTo(documentId);
                        assertThat(document.deleted()).isFalse();
                        assertThat(document.documentType()).isNull();
                      });
            });
  }

  @Test
  void correctingDocumentTypeRequiresEndpointAccessOwningOfficeAndValidInput() {
    String owner = TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN;
    String id =
        objectMapper.readTree(create(Map.of(), owner).getBody()).path("applicationId").asText();
    String documentId = uploadDraftEvidence(id);
    var request = Map.<String, Object>of("documentType", "COURT_ORDER");
    final int eventsBefore = eventCount(id);
    clearInvocations(sdsService);

    assertProblem(patchDocumentType(id, documentId, request, null), HttpStatus.UNAUTHORIZED);
    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_A_BLANK_NAME_BEARER_TOKEN,
            TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_A_USER_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_C_BOTH_SCOPES_BEARER_TOKEN,
            TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN,
            TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN)) {
      assertProblem(patchDocumentType(id, documentId, request, token), HttpStatus.FORBIDDEN);
    }
    var invalid = patchDocumentType(id, documentId, Map.of(), owner);
    assertProblem(invalid, HttpStatus.BAD_REQUEST);
    assertThat(objectMapper.readTree(invalid.getBody()).path("errors").isArray()).isTrue();
    assertThat(
            patchDocumentType(id, documentId, Map.of("documentType", "PDF"), owner).getStatusCode())
        .isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(eventCount(id)).isEqualTo(eventsBefore);
    assertThat(
            patchDocumentType(
                    id,
                    documentId,
                    request,
                    TestJwtDecoderConfig.OFFICE_A_PADDED_ACCOUNT_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(
            patchDocumentType(
                    id,
                    documentId,
                    request,
                    TestJwtDecoderConfig.OFFICE_A_PROVIDER_WITHOUT_ROLE_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(
            patchDocumentType(
                    id,
                    documentId,
                    Map.of("documentType", "MEANS_REPORT"),
                    TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    verifyNoInteractions(sdsService);
  }

  @Test
  void correctingDocumentTypeRequiresMembershipOfAnExistingOpenV1Draft() {
    String owner = TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN;
    String id =
        objectMapper.readTree(create(Map.of(), owner).getBody()).path("applicationId").asText();
    final String otherDraft =
        objectMapper.readTree(create(Map.of(), owner).getBody()).path("applicationId").asText();
    String documentId = uploadDraftEvidence(id);
    UUID legacy = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(legacy, "1A001B", null));
    final String legacyDocument = uploadDraftEvidence(legacy.toString());
    var request = Map.<String, Object>of("documentType", "COURT_ORDER");
    clearInvocations(sdsService);

    assertThat(
            patchDocumentType(UUID.randomUUID().toString(), documentId, request, owner)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(patchDocumentType(otherDraft, documentId, request, owner).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(patchDocumentType(legacy.toString(), legacyDocument, request, owner).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    String genesisEventId =
        jdbcTemplate.queryForObject(
            "SELECT event_identifier FROM axon.domain_event_entry"
                + " WHERE aggregate_identifier = ? AND payload_type = 'access.ApplicationDraftCreated'",
            String.class,
            id);
    eventContentStore.erase(List.of(genesisEventId));
    assertThat(
            patchDocumentType(id, documentId, request, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(patchDocumentType(id, documentId, request, owner).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    verifyNoInteractions(sdsService);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void submissionAndDocumentTypeChangeRespectStreamCommitOrder(boolean typeChangeCommitsFirst)
      throws Exception {
    String owner = TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN;
    String id =
        objectMapper.readTree(create(Map.of(), owner).getBody()).path("applicationId").asText();
    String documentId = uploadDraftEvidence(id);
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID())),
                    owner)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    clearInvocations(sdsService);
    var request = Map.<String, Object>of("documentType", "COURT_ORDER");
    var loaded = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    if (typeChangeCommitsFirst) {
      doAnswer(holdFirstAttempt(loaded, release))
          .when(submitHandler)
          .handle(any(), any(), any(), any(), any(), any(), any());
      assertThat(
              awaitOverlappingWrite(
                      () -> submit(id, 1, owner),
                      () ->
                          assertThat(
                                  patchDocumentType(id, documentId, request, owner).getStatusCode())
                              .isEqualTo(HttpStatus.OK),
                      loaded,
                      release)
                  .getStatusCode())
          .isEqualTo(HttpStatus.OK);
    } else {
      doAnswer(holdFirstAttempt(loaded, release))
          .when(documentTypeHandler)
          .handle(any(), any(), any(), any());
      assertThat(
              awaitOverlappingWrite(
                      () -> patchDocumentType(id, documentId, request, owner),
                      () ->
                          assertThat(submit(id, 1, owner).getStatusCode()).isEqualTo(HttpStatus.OK),
                      loaded,
                      release)
                  .getStatusCode())
          .isEqualTo(HttpStatus.CONFLICT);
    }
    String missingDocument = UUID.randomUUID().toString();
    assertThat(
            patchDocumentType(
                    id, missingDocument, request, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    var rejected = patchDocumentType(id, missingDocument, request, owner);
    assertProblem(rejected, HttpStatus.CONFLICT);
    assertThat(objectMapper.readTree(rejected.getBody()).path("detail").asText())
        .contains(id, "has already been submitted");
    verifyNoInteractions(sdsService);
    assertThat(
            downloadDraftEvidence(id, documentId, owner).getHeaders().getFirst("X-Document-Type"))
        .isEqualTo(typeChangeCommitsFirst ? "COURT_ORDER" : "GATEWAY_EVIDENCE");
  }

  @Test
  void theLaterOfTwoCompetingDocumentTypeChangesWinsWithoutAdvancingTheDraftVersion()
      throws Exception {
    String owner = TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN;
    var created = create(Map.of(), owner);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    String documentId = uploadDraftEvidence(id);
    var loaded = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    doAnswer(holdFirstAttempt(loaded, release))
        .when(documentTypeHandler)
        .handle(any(), any(), any(), any());

    var later =
        awaitOverlappingWrite(
            () -> patchDocumentType(id, documentId, Map.of("documentType", "MEANS_REPORT"), owner),
            () ->
                assertThat(
                        patchDocumentType(
                                id, documentId, Map.of("documentType", "COURT_ORDER"), owner)
                            .getStatusCode())
                    .isEqualTo(HttpStatus.OK),
            loaded,
            release);

    assertThat(later.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(objectMapper.readTree(later.getBody()).path("documentType").asText())
        .isEqualTo("MEANS_REPORT");
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT c.content ->> 'documentType' FROM axon.domain_event_entry e"
                    + " JOIN axon.event_content c ON c.event_id = e.event_identifier"
                    + " WHERE e.aggregate_identifier = ?"
                    + " AND e.payload_type = 'access.ApplicationDraftDocumentTypeUpdated'"
                    + " ORDER BY e.sequence_number",
                String.class,
                id))
        .containsExactly("COURT_ORDER", "MEANS_REPORT");
    assertThat(
            downloadDraftEvidence(id, documentId, owner).getHeaders().getFirst("X-Document-Type"))
        .isEqualTo("MEANS_REPORT");
    assertThat(
            objectMapper
                .readTree(get(created.getHeaders().getLocation(), owner).getBody())
                .path("version")
                .asLong())
        .isZero();
  }

  private static Answer<Object> holdFirstAttempt(CountDownLatch loaded, CountDownLatch release) {
    var attempts = new AtomicInteger();
    return invocation -> {
      if (attempts.incrementAndGet() == 1) {
        loaded.countDown();
        assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
      }
      return invocation.callRealMethod();
    };
  }

  private ResponseEntity<String> awaitOverlappingWrite(
      Supplier<ResponseEntity<String>> delayed,
      Runnable firstToCommit,
      CountDownLatch loaded,
      CountDownLatch release)
      throws Exception {
    var executor = Executors.newSingleThreadExecutor();
    try {
      final var inFlight = CompletableFuture.supplyAsync(delayed, executor);
      assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
      firstToCommit.run();
      release.countDown();
      return inFlight.get(30, TimeUnit.SECONDS);
    } finally {
      release.countDown();
      executor.shutdownNow();
      assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
    }
  }

  private String projectedModifiedAt(String id) {
    return jdbcTemplate.queryForObject(
        "SELECT modified_at::text FROM axon.application_current_state WHERE application_id = ?",
        String.class,
        UUID.fromString(id));
  }

  private String uploadDraftEvidence(String id) {
    String owner = TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN;
    byte[] content = "%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8);
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    var upload =
        uploadEvidence(
            "http://localhost:" + port + "/api/v0/applications/" + id + "/documents", owner);
    assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    String documentId = objectMapper.readTree(upload.getBody()).path("documentId").asText();
    when(sdsService.getEvidenceFile(
            UUID.fromString(id), UUID.fromString(documentId), documentId + ".PDF"))
        .thenReturn(new ByteArrayResource(content));
    return documentId;
  }

  private ResponseEntity<byte[]> downloadDraftEvidence(String id, String documentId, String token) {
    return restTemplate.exchange(
        "http://localhost:" + port + "/api/v0/applications/" + id + "/documents/" + documentId,
        HttpMethod.GET,
        new HttpEntity<>(headers(token)),
        byte[].class);
  }

  private ResponseEntity<String> patchDocumentType(
      String id, String documentId, Map<String, Object> body, String token) {
    return restTemplate.exchange(
        "http://localhost:" + port + "/api/v1/applications/" + id + "/documents/" + documentId,
        HttpMethod.PATCH,
        new HttpEntity<>(body, headers(token)),
        String.class);
  }

  private void assertProblem(ResponseEntity<String> response, HttpStatus status) {
    assertThat(response.getStatusCode()).isEqualTo(status);
    assertThat(response.getHeaders().getContentType())
        .isNotNull()
        .satisfies(
            type -> assertThat(type.isCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON)).isTrue());
    assertThat(objectMapper.readTree(response.getBody()).path("status").asInt())
        .isEqualTo(status.value());
  }

  private ResponseEntity<String> uploadEvidence(String documentsUrl, String token) {
    byte[] content = "%PDF-1.4\ncontent".getBytes(StandardCharsets.UTF_8);
    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add(
        "file",
        new ByteArrayResource(content) {
          @Override
          public String getFilename() {
            return "evidence.PDF";
          }
        });
    body.add("documentType", "GATEWAY_EVIDENCE");
    HttpHeaders multipart = headers(token);
    multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
    return restTemplate.postForEntity(
        documentsUrl, new HttpEntity<>(body, multipart), String.class);
  }

  private int eventCount(String applicationId) {
    return jdbcTemplate.queryForObject(
        "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?",
        Integer.class,
        applicationId);
  }

  @ParameterizedTest
  @ValueSource(booleans = {false, true})
  void deletesDraftEvidenceOnceUsingTheDownloadKey(boolean historicalUpload) {
    var created = create(Map.of(), DRAFT_DELETE_OWNER);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    UUID applicationId = UUID.fromString(id);
    UUID documentId;
    if (historicalUpload) {
      documentId = UUID.randomUUID();
      commandGateway.sendAndWait(
          new DraftUploadWithoutSuffix(applicationId, documentId, Instant.now()));
    } else {
      documentId = uploadEvidenceForDeletion(id);
    }
    String key = documentId + ".PdF";
    when(sdsService.getEvidenceFile(
            applicationId, documentId, historicalUpload ? "evidence.PdF" : key))
        .thenReturn(new ByteArrayResource(DRAFT_DELETE_EVIDENCE_BYTES));
    when(sdsService.deleteDraftEvidenceFile(applicationId, key))
        .thenAnswer(
            invocation -> {
              assertThat(deletionEvents(id)).hasSize(1);
              return new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion(key, 404)));
            });
    assertThat(downloadEvidenceForDeletion(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    clearInvocations(sdsService);

    var deleted = deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER);
    assertThat(deleted.getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(deleted.getBody()).isNull();
    verify(sdsService).deleteDraftEvidenceFile(applicationId, key);
    verifyNoMoreInteractions(sdsService);
    verifyNoInteractions(errorReporter);
    clearInvocations(sdsService);

    assertThat(deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(downloadEvidenceForDeletion(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    verifyNoInteractions(sdsService);
    var draft = get(created.getHeaders().getLocation(), DRAFT_DELETE_OWNER);
    assertThat(objectMapper.readTree(draft.getBody()).path("version").asLong()).isZero();
    assertThat(deletionEvents(id))
        .singleElement()
        .asString()
        .contains(documentId.toString())
        .doesNotContain("evidence.PdF", ".PdF", "filename");
  }

  @Test
  void draftEvidenceDeletionUsesDraftWriteAuthorityAndMembership() {
    var created = create(Map.of(), DRAFT_DELETE_OWNER);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    UUID documentId = uploadEvidenceForDeletion(id);
    final String otherId =
        objectMapper
            .readTree(create(Map.of(), DRAFT_DELETE_OWNER).getBody())
            .path("applicationId")
            .asText();
    clearInvocations(sdsService);

    assertProblem(deleteDraftEvidence(id, documentId, null), HttpStatus.UNAUTHORIZED);
    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN,
            TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN,
            TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_A_BLANK_NAME_BEARER_TOKEN,
            TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_A_USER_BEARER_TOKEN,
            TestJwtDecoderConfig.OFFICE_C_BOTH_SCOPES_BEARER_TOKEN)) {
      assertProblem(deleteDraftEvidence(id, documentId, token), HttpStatus.FORBIDDEN);
    }

    assertThat(
            deleteDraftEvidence(id, UUID.randomUUID(), TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    for (String incorrectId : List.of(otherId, UUID.randomUUID().toString())) {
      assertProblem(
          deleteDraftEvidence(incorrectId, documentId, DRAFT_DELETE_OWNER), HttpStatus.NOT_FOUND);
    }
    HttpHeaders missingService = headers(DRAFT_DELETE_OWNER);
    missingService.remove("X-Service-Name");
    var badRequest =
        restTemplate.exchange(
            "http://localhost:" + port + "/api/v1/applications/" + id + "/documents/" + documentId,
            HttpMethod.DELETE,
            new HttpEntity<>(missingService),
            String.class);
    assertThat(badRequest.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(badRequest.getHeaders().getContentType()).isEqualTo(MediaType.APPLICATION_JSON);
    assertThat(objectMapper.readTree(badRequest.getBody()).path("error").asText())
        .isEqualTo("Bad Request");
    assertThat(deletionEvents(id)).isEmpty();
    verifyNoInteractions(sdsService);

    String key = documentId + ".PdF";
    when(sdsService.deleteDraftEvidenceFile(UUID.fromString(id), key))
        .thenReturn(new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion(key, 204))));
    HttpHeaders textAccept = headers(TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN);
    textAccept.setAccept(List.of(MediaType.TEXT_PLAIN));
    assertThat(
            restTemplate
                .exchange(
                    "http://localhost:"
                        + port
                        + "/api/v1/applications/"
                        + id
                        + "/documents/"
                        + documentId,
                    HttpMethod.DELETE,
                    new HttpEntity<>(textAccept),
                    String.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    verify(sdsService).deleteDraftEvidenceFile(UUID.fromString(id), key);
    verifyNoMoreInteractions(sdsService);
  }

  @Test
  void draftEvidenceDeletionHidesLegacyAndErasedDraftsFromTheOwningProvider() {
    var legacyId = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(legacyId, "1A001B", null));
    UUID legacyDocumentId = uploadEvidenceForDeletion(legacyId.toString());

    var created = create(Map.of("stash", Map.of("saved", true)), DRAFT_DELETE_OWNER);
    String erasedId = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    final UUID erasedDocumentId = uploadEvidenceForDeletion(erasedId);
    String erasedEventId =
        jdbcTemplate.queryForObject(
            "SELECT event_identifier FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                + " AND payload_type = 'access.ApplicationDraftCreated'",
            String.class,
            erasedId);
    eventContentStore.erase(List.of(erasedEventId));
    clearInvocations(sdsService);

    assertThat(
            deleteDraftEvidence(legacyId.toString(), legacyDocumentId, DRAFT_DELETE_OWNER)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(deleteDraftEvidence(erasedId, erasedDocumentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(deletionEvents(legacyId.toString())).isEmpty();
    assertThat(deletionEvents(erasedId)).isEmpty();
    verifyNoInteractions(sdsService);
  }

  @ParameterizedTest
  @ValueSource(strings = {"timeout", "wrong key", "accepted", "missing status", "no response"})
  void draftEvidenceDeletionIsFinalThroughSubmissionWhenCleanupIsUnconfirmed(String failure) {
    String id = createSubmittableDraftForDeletion();
    UUID applicationId = UUID.fromString(id);
    UUID documentId = uploadEvidenceForDeletion(id);
    String key = documentId + ".PdF";
    when(sdsService.deleteDraftEvidenceFile(applicationId, key))
        .thenAnswer(
            invocation ->
                switch (failure) {
                  case "timeout" -> throw new ResourceAccessException("timeout for " + key);
                  case "wrong key" ->
                      new SdsDeleteResult(
                          List.of(new SdsDeleteResult.DocumentDeletion(documentId + ".pdf", 404)));
                  case "accepted" ->
                      new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion(key, 202)));
                  case "missing status" ->
                      new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion(key, null)));
                  case "no response" -> null;
                  default -> throw new AssertionError(failure);
                });
    clearInvocations(sdsService);

    assertThat(deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    String diagnostic =
        failure.equals("timeout")
            ? "SDS document cleanup failed: ResourceAccessException"
            : "SDS did not confirm document cleanup";
    verify(errorReporter)
        .report(
            contains("applicationId=" + id + " documentId=" + documentId),
            argThat(
                exception ->
                    exception.getCause() == null && diagnostic.equals(exception.getMessage())));
    assertThat(downloadEvidenceForDeletion(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);

    assertThat(submit(id, 1, DRAFT_DELETE_OWNER).getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(
            downloadEvidenceForDeletion(id, documentId, TestJwtDecoderConfig.BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(applicationDataStore.get(applicationId, 0L).documentFilenames()).isEmpty();
    assertThat(deletionEvents(id)).hasSize(1);
    verify(sdsService).deleteDraftEvidenceFile(applicationId, key);
    verifyNoMoreInteractions(sdsService);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void draftEvidenceDeletionAndSubmissionFollowCommitOrder(boolean deleteFirst) throws Exception {
    String id = createSubmittableDraftForDeletion();
    UUID applicationId = UUID.fromString(id);
    UUID documentId = uploadEvidenceForDeletion(id);
    String key = documentId + ".PdF";
    when(sdsService.getEvidenceFile(applicationId, documentId, key))
        .thenReturn(new ByteArrayResource(DRAFT_DELETE_EVIDENCE_BYTES));
    when(sdsService.deleteDraftEvidenceFile(applicationId, key))
        .thenReturn(new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion(key, 204))));
    clearInvocations(sdsService);

    CountDownLatch loaded = new CountDownLatch(1);
    CountDownLatch release = new CountDownLatch(1);
    AtomicInteger attempts = new AtomicInteger();
    Answer<Object> pauseOnce =
        invocation -> {
          if (attempts.incrementAndGet() == 1) {
            loaded.countDown();
            assertThat(release.await(20, TimeUnit.SECONDS)).isTrue();
          }
          return invocation.callRealMethod();
        };
    if (deleteFirst) {
      doAnswer(pauseOnce)
          .when(submitHandler)
          .handle(any(), any(), any(), any(), any(), any(), any());
    } else {
      doAnswer(pauseOnce).when(deleteHandler).handle(any(), any(), any(), any());
    }

    try (var executor = Executors.newSingleThreadExecutor()) {
      try {
        final var staleRequest =
            CompletableFuture.supplyAsync(
                () ->
                    deleteFirst
                        ? submit(id, 1, DRAFT_DELETE_OWNER)
                        : deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER),
                executor);
        assertThat(loaded.await(10, TimeUnit.SECONDS)).isTrue();
        if (deleteFirst) {
          assertThat(deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
              .isEqualTo(HttpStatus.NO_CONTENT);
        } else {
          assertThat(submit(id, 1, DRAFT_DELETE_OWNER).getStatusCode()).isEqualTo(HttpStatus.OK);
        }
        release.countDown();
        assertThat(staleRequest.get(30, TimeUnit.SECONDS).getStatusCode())
            .isEqualTo(deleteFirst ? HttpStatus.OK : HttpStatus.CONFLICT);
      } finally {
        release.countDown();
      }
    }

    var closedDraft = deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER);
    assertProblem(closedDraft, HttpStatus.CONFLICT);
    assertThat(objectMapper.readTree(closedDraft.getBody()).path("detail").asText())
        .contains(id, "has already been submitted");
    assertThat(
            deleteDraftEvidence(id, documentId, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    var filenames = applicationDataStore.get(applicationId, 0L).documentFilenames();
    if (deleteFirst) {
      assertThat(filenames).isEmpty();
      verify(sdsService).deleteDraftEvidenceFile(applicationId, key);
      assertThat(deletionEvents(id)).hasSize(1);
    } else {
      assertThat(filenames).containsExactly(Map.entry(documentId, "evidence.PdF"));
      assertThat(deletionEvents(id)).isEmpty();
    }
    verifyNoMoreInteractions(sdsService);

    var submitted =
        get(
            URI.create("http://localhost:" + port + "/api/v0/applications/" + id),
            TestJwtDecoderConfig.BEARER_TOKEN);
    assertThat(submitted.getStatusCode()).isEqualTo(HttpStatus.OK);
    var submittedBody = objectMapper.readTree(submitted.getBody());
    assertThat(submittedBody.path("version").asLong()).isEqualTo(1);
    var downloaded = downloadEvidenceForDeletion(id, documentId, TestJwtDecoderConfig.BEARER_TOKEN);
    assertThat(downloaded.getStatusCode())
        .isEqualTo(deleteFirst ? HttpStatus.NOT_FOUND : HttpStatus.OK);
    var visibleEvidence = submittedBody.path("uploadedDocuments");
    if (deleteFirst) {
      assertThat(visibleEvidence.isEmpty()).isTrue();
    } else {
      assertThat(visibleEvidence)
          .singleElement()
          .satisfies(
              document ->
                  assertThat(document.path("documentId").asText())
                      .isEqualTo(documentId.toString()));
      assertThat(downloaded.getBody()).containsExactly(DRAFT_DELETE_EVIDENCE_BYTES);
      verify(sdsService).getEvidenceFile(applicationId, documentId, key);
    }
    verifyNoMoreInteractions(sdsService);
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void documentTypeChangeAndDeletionRespectStreamCommitOrder(boolean deleteFirst) throws Exception {
    var created = create(Map.of(), DRAFT_DELETE_OWNER);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    UUID applicationId = UUID.fromString(id);
    UUID documentId = uploadEvidenceForDeletion(id);
    String key = documentId + ".PdF";
    when(sdsService.deleteDraftEvidenceFile(applicationId, key))
        .thenReturn(new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion(key, 204))));
    clearInvocations(sdsService);

    var loaded = new CountDownLatch(1);
    var release = new CountDownLatch(1);
    Supplier<ResponseEntity<String>> patch =
        () ->
            patchDocumentType(
                id,
                documentId.toString(),
                Map.of("documentType", "COURT_ORDER"),
                DRAFT_DELETE_OWNER);
    Supplier<ResponseEntity<String>> delete =
        () -> deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER);
    if (deleteFirst) {
      doAnswer(holdFirstAttempt(loaded, release))
          .when(documentTypeHandler)
          .handle(any(), any(), any(), any());
    } else {
      doAnswer(holdFirstAttempt(loaded, release))
          .when(deleteHandler)
          .handle(any(), any(), any(), any());
    }

    var firstToCommit = deleteFirst ? delete : patch;
    var delayed = deleteFirst ? patch : delete;
    var second =
        awaitOverlappingWrite(
            delayed,
            () ->
                assertThat(firstToCommit.get().getStatusCode())
                    .isEqualTo(deleteFirst ? HttpStatus.NO_CONTENT : HttpStatus.OK),
            loaded,
            release);
    assertThat(second.getStatusCode())
        .isEqualTo(deleteFirst ? HttpStatus.NOT_FOUND : HttpStatus.NO_CONTENT);

    assertThat(patch.get().getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(downloadEvidenceForDeletion(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(delete.get().getStatusCode()).isEqualTo(HttpStatus.NO_CONTENT);
    verify(sdsService).deleteDraftEvidenceFile(applicationId, key);
    verifyNoMoreInteractions(sdsService);
    assertThat(
            objectMapper
                .readTree(get(created.getHeaders().getLocation(), DRAFT_DELETE_OWNER).getBody())
                .path("version")
                .asLong())
        .isZero();
    assertThat(
            jdbcTemplate.queryForList(
                "SELECT payload_type FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                    + " AND payload_type IN ('access.ApplicationDraftDocumentTypeUpdated',"
                    + " 'access.ApplicationDraftDocumentDeleted') ORDER BY sequence_number",
                String.class,
                id))
        .containsExactlyElementsOf(
            deleteFirst
                ? List.of("access.ApplicationDraftDocumentDeleted")
                : List.of(
                    "access.ApplicationDraftDocumentTypeUpdated",
                    "access.ApplicationDraftDocumentDeleted"));
  }

  @Test
  void rolledBackDraftEvidenceDeletionDoesNotStartCleanup() {
    var created = create(Map.of(), DRAFT_DELETE_OWNER);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    UUID documentId = uploadEvidenceForDeletion(id);
    clearInvocations(sdsService);
    jdbcTemplate.execute(
        """
        CREATE FUNCTION axon.reject_draft_document_delete() RETURNS trigger AS $$
        BEGIN
          IF NEW.aggregate_identifier = '%s'
              AND NEW.payload_type = 'access.ApplicationDraftDocumentDeleted' THEN
            RAISE EXCEPTION 'forced failure';
          END IF;
          RETURN NEW;
        END;
        $$ LANGUAGE plpgsql
        """
            .formatted(id));
    try {
      jdbcTemplate.execute(
          """
          CREATE TRIGGER reject_draft_document_delete BEFORE INSERT ON axon.domain_event_entry
          FOR EACH ROW EXECUTE FUNCTION axon.reject_draft_document_delete()
          """);
      assertProblem(
          deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER),
          HttpStatus.INTERNAL_SERVER_ERROR);
      assertThat(deletionEvents(id)).isEmpty();
      verifyNoInteractions(sdsService);
    } finally {
      jdbcTemplate.execute(
          "DROP TRIGGER IF EXISTS reject_draft_document_delete ON axon.domain_event_entry");
      jdbcTemplate.execute("DROP FUNCTION IF EXISTS axon.reject_draft_document_delete()");
    }
    when(sdsService.getEvidenceFile(UUID.fromString(id), documentId, documentId + ".PdF"))
        .thenReturn(new ByteArrayResource(DRAFT_DELETE_EVIDENCE_BYTES));
    assertThat(downloadEvidenceForDeletion(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }

  @Test
  void replayPreservesDeletionWithoutRewindingLastModifiedOrRepeatingCleanup() {
    var created = create(Map.of(), DRAFT_DELETE_OWNER);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    UUID applicationId = UUID.fromString(id);
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2099-01-01T00:00:00Z");
    commandGateway.sendAndWait(new DraftUploadWithoutSuffix(applicationId, documentId, uploadedAt));
    String key = documentId + ".PdF";
    when(sdsService.deleteDraftEvidenceFile(applicationId, key))
        .thenReturn(new SdsDeleteResult(List.of(new SdsDeleteResult.DocumentDeletion(key, 204))));
    assertThat(deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    verify(sdsService).deleteDraftEvidenceFile(applicationId, key);
    clearInvocations(sdsService);

    awaitProjectedDeletion(applicationId, documentId, uploadedAt);
    resetDocumentProjections(applicationId);
    awaitProjectedDeletion(applicationId, documentId, uploadedAt);
    assertThat(downloadEvidenceForDeletion(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(deleteDraftEvidence(id, documentId, DRAFT_DELETE_OWNER).getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    assertThat(deletionEvents(id)).hasSize(1);
    verifyNoInteractions(sdsService);
  }

  private void resetDocumentProjections(UUID applicationId) {
    var processors = axonConfiguration.getComponents(StreamingEventProcessor.class);
    var projections =
        List.of(
            processors.get("application-projection"),
            processors.get("application-list-index-projection"),
            processors.get("lifecycle-stream"));
    projections.forEach(processor -> processor.shutdown().join());
    try {
      projections.forEach(processor -> processor.resetTokens().join());
      assertThat(applicationReadRepository.findById(applicationId)).isEmpty();
    } finally {
      projections.forEach(processor -> processor.start().join());
    }
  }

  private void awaitProjectedDeletion(UUID applicationId, UUID documentId, Instant uploadedAt) {
    await()
        .atMost(Duration.ofSeconds(15))
        .untilAsserted(
            () -> {
              var row = applicationReadRepository.findById(applicationId).orElseThrow();
              assertThat(row.getModifiedAt()).isEqualTo(uploadedAt);
              assertThat(row.getUploadedDocuments())
                  .singleElement()
                  .satisfies(
                      document -> {
                        assertThat(document.documentId()).isEqualTo(documentId);
                        assertThat(document.deleted()).isTrue();
                      });
              assertThat(
                      jdbcTemplate.queryForObject(
                          "SELECT uploaded_documents::text FROM axon.application_current_state WHERE application_id = ?",
                          String.class,
                          applicationId))
                  .doesNotContain("evidence.PdF", "filename");
            });
  }

  private String createSubmittableDraftForDeletion() {
    var created = create(Map.of(), DRAFT_DELETE_OWNER);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-123",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID())),
                    DRAFT_DELETE_OWNER)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    return id;
  }

  private List<String> deletionEvents(String id) {
    return jdbcTemplate.queryForList(
        "SELECT convert_from(payload, 'UTF8') FROM axon.domain_event_entry"
            + " WHERE aggregate_identifier = ? AND payload_type = 'access.ApplicationDraftDocumentDeleted'",
        String.class,
        id);
  }

  private UUID uploadEvidenceForDeletion(String id) {
    when(sdsService.saveEvidenceFile(any(), any(), any()))
        .thenReturn(new SdsUploadResult(null, null, "checksum"));
    MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();
    body.add(
        "file",
        new ByteArrayResource(DRAFT_DELETE_EVIDENCE_BYTES) {
          @Override
          public String getFilename() {
            return "evidence.PdF";
          }
        });
    body.add("documentType", "GATEWAY_EVIDENCE");
    HttpHeaders multipart = headers(DRAFT_DELETE_OWNER);
    multipart.setContentType(MediaType.MULTIPART_FORM_DATA);
    var upload =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/applications/" + id + "/documents",
            new HttpEntity<>(body, multipart),
            String.class);
    assertThat(upload.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    return UUID.fromString(objectMapper.readTree(upload.getBody()).path("documentId").asText());
  }

  private ResponseEntity<String> deleteDraftEvidence(String id, UUID documentId, String token) {
    return restTemplate.exchange(
        "http://localhost:" + port + "/api/v1/applications/" + id + "/documents/" + documentId,
        HttpMethod.DELETE,
        new HttpEntity<>(headers(token)),
        String.class);
  }

  private ResponseEntity<byte[]> downloadEvidenceForDeletion(
      String id, UUID documentId, String token) {
    return restTemplate.exchange(
        "http://localhost:" + port + "/api/v0/applications/" + id + "/documents/" + documentId,
        HttpMethod.GET,
        new HttpEntity<>(headers(token)),
        byte[].class);
  }

  @Test
  void publishesDraftEvidenceDeletionWithoutChangingExistingDocumentRoutes() {
    var response = restTemplate.getForEntity("/v3/api-docs", String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    var openApi = objectMapper.readTree(response.getBody());
    var paths = openApi.path("paths");
    var operation =
        paths.path("/api/v1/applications/{applicationId}/documents/{documentId}").path("delete");
    assertThat(operation.path("operationId").asText())
        .isEqualTo("deleteApplicationDraftDocumentV1");
    var responses = operation.path("responses");
    for (String code : List.of("204", "400", "401", "403", "404", "409", "500")) {
      assertThat(responses.has(code)).as("DELETE response %s", code).isTrue();
    }
    assertThat(responses.path("204").has("content")).isFalse();
    var patch =
        paths.path("/api/v1/applications/{applicationId}/documents/{documentId}").path("patch");
    assertThat(patch.at("/responses/200/content").size()).isEqualTo(1);
    assertResponseSchema(
        openApi, patch, "200", "application~1json", "UpdateApplicationDraftDocumentTypeV1Response");
    for (var mutation : List.of(operation, patch)) {
      for (String code : List.of("401", "403", "404", "409", "500")) {
        assertResponseSchema(openApi, mutation, code, "application~1problem+json", "ApiProblem");
        assertThat(mutation.at("/responses/" + code + "/content").size()).isEqualTo(1);
      }
      assertResponseSchema(openApi, mutation, "400", "application~1json", "MvcBadRequest");
    }
    assertResponseSchema(openApi, patch, "400", "application~1problem+json", "ValidationProblem");
    assertThat(openApi.at("/components/schemas/ValidationProblem/allOf/0/$ref").asText())
        .isEqualTo("#/components/schemas/ApiProblem");
    assertThat(operation.path("parameters"))
        .anySatisfy(
            parameter -> {
              assertThat(parameter.path("name").asText()).isEqualTo("X-Service-Name");
              assertThat(parameter.path("required").asBoolean()).isTrue();
            });
    assertThat(paths.path("/api/v0/applications/{id}/documents").has("post")).isTrue();
    assertThat(paths.path("/api/v0/applications/{applicationId}/documents/{documentId}").has("get"))
        .isTrue();
    assertThat(
            paths
                .path("/api/v0/prior-authorities/{priorAuthorityId}/documents/{documentId}")
                .has("delete"))
        .isTrue();
  }

  private void assertResponseSchema(
      JsonNode openApi, JsonNode operation, String status, String mediaType, String model) {
    var reference =
        operation.at("/responses/" + status + "/content/" + mediaType + "/schema/$ref").asText();
    assertThat(reference)
        .as("%s response %s (%s)", operation.path("operationId").asText(), status, mediaType)
        .isEqualTo("#/components/schemas/" + model);
    assertThat(openApi.at(reference.substring(1)).isObject()).isTrue();
  }

  @Test
  void onlyProvidersCanReadDrafts() {
    assertThat(create(Map.of(), TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(create(Map.of(), TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    URI location = created.getHeaders().getLocation();
    assertThat(get(location, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(get(location, TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(get(location, TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(get(location, TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(
            get(location, TestJwtDecoderConfig.DELEGATED_WITHOUT_ROLE_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(
            get(location, TestJwtDecoderConfig.PROVIDER_WITHOUT_ROLE_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    ResponseEntity<String> officeC =
        create(Map.of("officeCode", "3C003D"), TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN);
    assertThat(
            get(
                    officeC.getHeaders().getLocation(),
                    TestJwtDecoderConfig.PROVIDER_WITHOUT_ROLE_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(get(location, TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.OK);
    URI missing =
        URI.create("http://localhost:" + port + "/api/v0/applications/" + UUID.randomUUID());
    assertThat(get(missing, TestJwtDecoderConfig.BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
    assertThat(get(location, TestJwtDecoderConfig.UNSCOPED_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(get(location, TestJwtDecoderConfig.OTHER_SERVICE_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.FORBIDDEN);
    assertThat(get(location, null).getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
  }

  @Test
  void draftWithoutRecordedOfficeIsNotReadable() {
    UUID id = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(id, null, null));
    URI location = URI.create("http://localhost:" + port + "/api/v0/applications/" + id);

    assertThat(get(location, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void v1DraftReadRequiresProviderScopeAndMatchingOffice() throws Exception {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("step", "saved")), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "applicationContent",
                        Map.of("saved", "content"),
                        "stash",
                        Map.of("step", "saved")),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);

    ResponseEntity<String> read =
        get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode draft = objectMapper.readTree(read.getBody());
    assertThat(draft.path("lifecycle").asText()).isEqualTo("DRAFT");
    assertThat(draft.path("applicationContent").path("saved").asText()).isEqualTo("content");
    assertThat(draft.path("stash").path("step").asText()).isEqualTo("saved");
    assertThat(draft.path("version").asLong()).isEqualTo(1);

    for (String token :
        List.of(
            TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN,
            TestJwtDecoderConfig.NO_ACCOUNTS_BEARER_TOKEN,
            TestJwtDecoderConfig.BEARER_TOKEN)) {
      assertThat(get(created.getHeaders().getLocation(), token).getStatusCode())
          .isEqualTo(HttpStatus.NOT_FOUND);
    }
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.BOTH_SCOPES_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);

    ResponseEntity<String> officeC =
        create(Map.of("officeCode", "3C003D"), TestJwtDecoderConfig.OFFICE_C_BEARER_TOKEN);
    assertThat(
            get(
                    officeC.getHeaders().getLocation(),
                    TestJwtDecoderConfig.PROVIDER_WITHOUT_ROLE_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
  }

  @Test
  void v1ReadHidesLegacyDraftWithoutRecordedOffice() {
    UUID draftWithoutOffice = UUID.randomUUID();
    commandGateway.sendAndWait(new HistoricalDraftCommand(draftWithoutOffice, null, null));

    URI location =
        URI.create("http://localhost:" + port + "/api/v1/applications/" + draftWithoutOffice);
    assertThat(get(location, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void v1ReadReturnsSubmittedApplicationsCreatedThroughV0() throws Exception {
    UUID id = UUID.randomUUID();
    Map<String, Object> content = validApplicationContent(id, UUID.randomUUID());
    ResponseEntity<String> created =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/applications",
            new HttpEntity<>(
                Map.of(
                    "id",
                    id,
                    "status",
                    "APPLICATION_SUBMITTED",
                    "laaReference",
                    "LAA-LEGACY",
                    "applicationContent",
                    content),
                headers(TestJwtDecoderConfig.BEARER_TOKEN)),
            String.class);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);

    ResponseEntity<String> read =
        get(
            URI.create("http://localhost:" + port + "/api/v1/applications/" + id),
            TestJwtDecoderConfig.BEARER_TOKEN);
    assertThat(read.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode submitted = objectMapper.readTree(read.getBody());
    assertThat(submitted.path("lifecycle").asText()).isEqualTo("SUBMITTED");
    assertThat(submitted.path("status").asText()).isEqualTo("APPLICATION_SUBMITTED");
    assertThat(submitted.path("laaReference").asText()).isEqualTo("LAA-LEGACY");
    assertThat(submitted.path("stash").isMissingNode()).isTrue();
  }

  @Test
  void submittedV1ReadDoesNotFallBackToDraftWhenSubmittedContentWasErased() throws Exception {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("private", "draft-only")),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of(
                        "version",
                        0,
                        "laaReference",
                        "LAA-ERASED",
                        "applicationContent",
                        validApplicationContent(UUID.randomUUID(), UUID.randomUUID())),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    assertThat(submit(id, 1, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isIn(HttpStatus.OK, HttpStatus.ACCEPTED);

    String submittedEventId =
        jdbcTemplate.queryForObject(
            "SELECT event_identifier FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                + " AND payload_type = 'access.ApplicationCreated'",
            String.class,
            id);
    eventContentStore.erase(List.of(submittedEventId));

    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void applicationReadContractsDeclareV0SubmittedAndV1LifecycleSchemas() throws Exception {
    ResponseEntity<String> response = restTemplate.getForEntity("/v3/api-docs", String.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    JsonNode openApi = objectMapper.readTree(response.getBody());

    JsonNode v0GetOperation = openApi.at("/paths/~1api~1v0~1applications~1{id}/get");
    JsonNode v0ResponseSchema =
        v0GetOperation.at("/responses/200/content/application~1json/schema");
    assertThat(v0ResponseSchema.at("/$ref").asText()).endsWith("/ApplicationResponse");
    assertThat(v0ResponseSchema.has("oneOf")).isFalse();

    JsonNode getOperation = openApi.at("/paths/~1api~1v1~1applications~1{applicationId}/get");
    assertThat(getOperation.at("/responses/200/content/application~1json/schema/$ref").asText())
        .endsWith("/ApplicationV1Response");
    JsonNode responseSchema = openApi.at("/components/schemas/ApplicationV1Response");
    assertThat(responseSchema.at("/discriminator/propertyName").asText()).isEqualTo("lifecycle");
    assertThat(responseSchema.at("/discriminator/mapping/DRAFT").asText())
        .endsWith("/ApplicationDraftV1Response");
    assertThat(responseSchema.at("/discriminator/mapping/SUBMITTED").asText())
        .endsWith("/ApplicationSubmittedV1Response");
    assertThat(responseSchema.at("/oneOf/0/$ref").asText()).endsWith("/ApplicationDraftV1Response");
    assertThat(responseSchema.at("/oneOf/1/$ref").asText())
        .endsWith("/ApplicationSubmittedV1Response");
    JsonNode draftVariant = openApi.at("/components/schemas/ApplicationDraftV1Response");
    assertThat(draftVariant.toString())
        .as("ApplicationDraftV1Response schema: %s", draftVariant)
        .contains("ApplicationDraftResponse", "lifecycle");
    JsonNode draftSchema = openApi.at("/components/schemas/ApplicationDraftResponse");
    assertThat(draftSchema.at("/properties/uploadedDocuments/items/$ref").asText())
        .isEqualTo("#/components/schemas/ApplicationDocumentResponse");
    assertThat(draftSchema.at("/required").toString()).contains("uploadedDocuments");
    JsonNode submittedVariant = openApi.at("/components/schemas/ApplicationSubmittedV1Response");
    assertThat(submittedVariant.toString())
        .as("ApplicationSubmittedV1Response schema: %s", submittedVariant)
        .contains("lifecycle");
  }

  @Test
  void legacyDraftCreatedViaV0IsHiddenFromBothApplicationReadsEvenForItsProvider() {
    UUID legacyId = UUID.randomUUID();
    ResponseEntity<String> created =
        restTemplate.postForEntity(
            "http://localhost:" + port + "/api/v0/application-drafts",
            new HttpEntity<>(
                Map.of(
                    "id",
                    legacyId,
                    "status",
                    "APPLICATION_SUBMITTED",
                    "laaReference",
                    "LAA-LEGACY",
                    "applicationContent",
                    validApplicationContent(legacyId, UUID.randomUUID())),
                headers(TestJwtDecoderConfig.BEARER_TOKEN)),
            String.class);
    assertThat(created.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(objectMapper.readTree(created.getBody()).path("applicationId").asText())
        .isEqualTo(legacyId.toString());
    String officeCode =
        jdbcTemplate.queryForObject(
            "SELECT convert_from(payload, 'UTF8')::jsonb ->> 'officeCode'"
                + " FROM axon.domain_event_entry"
                + " WHERE aggregate_identifier = ? AND payload_type = 'access.ApplicationDraftStarted'",
            String.class,
            legacyId.toString());
    assertThat(officeCode).isEqualTo("1A001B");

    for (String version : List.of("v0", "v1")) {
      URI location =
          URI.create("http://localhost:" + port + "/api/" + version + "/applications/" + legacyId);
      assertThat(get(location, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
          .as("%s application read", version)
          .isEqualTo(HttpStatus.NOT_FOUND);
    }
  }

  @Test
  void openVersionedDraftRemainsHiddenFromV0ApplicationRead() throws Exception {
    ResponseEntity<String> versionedDraft =
        create(
            Map.of("stash", Map.of("step", "saved")), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String versionedId =
        objectMapper.readTree(versionedDraft.getBody()).path("applicationId").asText();
    URI versionedLocation =
        URI.create("http://localhost:" + port + "/api/v0/applications/" + versionedId);

    assertThat(get(versionedLocation, TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN).getStatusCode())
        .isEqualTo(HttpStatus.NOT_FOUND);
  }

  @Test
  void erasedDraftContentCannotBeRecoveredFromReadCopies() {
    ResponseEntity<String> created =
        create(
            Map.of("stash", Map.of("errors", "secret-error")),
            TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    Map<String, Object> row =
        jdbcTemplate.queryForMap(
            "SELECT e.event_identifier, convert_from(e.payload, 'UTF8') AS payload, c.content::text AS content"
                + " FROM axon.domain_event_entry e JOIN axon.event_content c ON c.event_id = e.event_identifier"
                + " WHERE e.aggregate_identifier = ? AND e.payload_type = 'access.ApplicationDraftCreated'",
            id);
    assertThat(
            jdbcTemplate.queryForObject(
                "SELECT count(*) FROM axon.domain_event_entry WHERE aggregate_identifier = ?"
                    + " AND payload_type = 'access.ApplicationDraftStarted'",
                Integer.class,
                id))
        .isZero();
    assertThat(row.get("payload").toString()).contains(id).doesNotContain("secret", "secret-error");
    JsonNode content = objectMapper.readTree(row.get("content").toString());
    assertThat(content.path("applicationContent").isEmpty()).isTrue();
    assertThat(content.path("stash").path("errors").asText()).isEqualTo("secret-error");
    eventContentStore.erase(List.of((String) row.get("event_identifier")));
    assertThat(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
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
    ResponseEntity<String> created = create(Map.of(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN);
    String id = objectMapper.readTree(created.getBody()).path("applicationId").asText();
    assertThat(
            update(
                    id,
                    Map.of("version", 0, "applicationContent", Map.of("incomplete", true)),
                    TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getStatusCode())
        .isEqualTo(HttpStatus.OK);
    String base = "http://localhost:" + port;
    ResponseEntity<String> update =
        restTemplate.exchange(
            base + "/api/v1/applications/" + id,
            HttpMethod.PUT,
            new HttpEntity<>(
                Map.of("applicationContent", Map.of("changed", true)),
                headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)),
            String.class);
    assertThat(update.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    for (String path : List.of("/api/v0/application-drafts/", "/api/v1/applications/")) {
      ResponseEntity<String> submit =
          restTemplate.postForEntity(
              base + path + id + "/submit",
              new HttpEntity<>(headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)),
              String.class);
      assertThat(submit.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    }
    Map<String, Object> validContent =
        validApplicationContent(UUID.randomUUID(), UUID.randomUUID());
    ResponseEntity<String> directCreate =
        restTemplate.postForEntity(
            base + "/api/v0/applications",
            new HttpEntity<>(
                Map.of(
                    "id",
                    id,
                    "status",
                    "APPLICATION_SUBMITTED",
                    "laaReference",
                    "LAA-123",
                    "applicationContent",
                    validContent),
                headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)),
            String.class);
    assertThat(directCreate.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    ResponseEntity<String> directUpdate =
        restTemplate.exchange(
            base + "/api/v0/applications/" + id,
            HttpMethod.PATCH,
            new HttpEntity<>(
                Map.of("status", "APPLICATION_SUBMITTED", "applicationContent", validContent),
                headers(TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)),
            String.class);
    assertThat(directUpdate.getStatusCode().is2xxSuccessful()).isFalse();
    JsonNode draft =
        objectMapper.readTree(
            get(created.getHeaders().getLocation(), TestJwtDecoderConfig.OFFICE_A_BEARER_TOKEN)
                .getBody());
    assertThat(draft.path("applicationContent").path("incomplete").asBoolean()).isTrue();
    assertThat(draft.path("applicationContent").has("changed")).isFalse();
  }

  private ResponseEntity<String> create(Map<String, Object> body, String token) {
    Map<String, Object> request = new java.util.HashMap<>(body);
    request.putIfAbsent("officeCode", "1A001B");
    return restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v1/applications",
        new HttpEntity<>(request, headers(token)),
        String.class);
  }

  private ResponseEntity<String> get(URI location, String token) {
    return restTemplate.exchange(
        location, HttpMethod.GET, new HttpEntity<>(headers(token)), String.class);
  }

  private ResponseEntity<String> update(String id, Map<String, Object> body, String token) {
    return restTemplate.exchange(
        "http://localhost:" + port + "/api/v1/applications/" + id,
        HttpMethod.PUT,
        new HttpEntity<>(body, headers(token)),
        String.class);
  }

  private ResponseEntity<String> submit(String id, long version, String token) {
    return restTemplate.postForEntity(
        "http://localhost:" + port + "/api/v1/applications/" + id + "/submit",
        new HttpEntity<>(Map.of("version", version), headers(token)),
        String.class);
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
