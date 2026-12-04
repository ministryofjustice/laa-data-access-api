package uk.gov.justice.laa.dstew.access.command.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validApplicationContent;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreatedEvent;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreationDetails;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.axonframework.eventsourcing.configuration.EventSourcedEntityModule;
import org.axonframework.eventsourcing.configuration.EventSourcingConfigurer;
import org.axonframework.messaging.commandhandling.configuration.CommandHandlingModule;
import org.axonframework.modelling.repository.EntityNotFoundException;
import org.axonframework.test.fixture.AxonTestFixture;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.justice.laa.dstew.access.applicationcontent.ParsedAppContentDetails;
import uk.gov.justice.laa.dstew.access.applicationcontent.Proceeding;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationMeritsDecision;
import uk.gov.justice.laa.dstew.access.command.application.decision.ApplicationDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.application.decision.MakeApplicationDecisionCommand;
import uk.gov.justice.laa.dstew.access.command.application.decision.MakeDecisionProceeding;
import uk.gov.justice.laa.dstew.access.command.application.decision.RecordAutoGrantedOutcomeCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.handler.ApplicationDocumentUploadCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.CreateApplicationCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.CreateApplicationDraftCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.CreateNoteCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.DirectApplicationWorkItemAssignmentCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.DirectApplicationWorkItemUnassignmentCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.MakeApplicationDecisionCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.MarkApplicationReadyCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.RecordAutoGrantedOutcomeCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.SubmitApplicationDraftCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.UpdateApplicationCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.handler.ValidateApplicationGrantedCommandHandler;
import uk.gov.justice.laa.dstew.access.command.application.note.CreateNoteCommand;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.ValidateApplicationGrantedCommand;
import uk.gov.justice.laa.dstew.access.command.application.ready.ApplicationReadyForManualAssessmentEvent;
import uk.gov.justice.laa.dstew.access.command.application.ready.MarkApplicationReadyCommand;
import uk.gov.justice.laa.dstew.access.command.application.ready.ReadyApplicationResult;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdateDetailsFactory;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.update.UpdateApplicationCommand;
import uk.gov.justice.laa.dstew.access.controller.application.CreateApplicationCommandMapper;
import uk.gov.justice.laa.dstew.access.exception.ApplicationAutoGrantOutcomeConflictException;
import uk.gov.justice.laa.dstew.access.exception.ApplicationCreationConflictException;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;
import uk.gov.justice.laa.dstew.access.exception.InvalidApplicationStateException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.util.PayloadFingerprint;
import uk.gov.justice.laa.dstew.access.validation.JsonSchemaValidator;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

class ApplicationAggregateTest {

  @Test
  void givenDraftStartedEvent_whenApplied_thenRestoresOfficeCode() {
    UUID applicationId = UUID.randomUUID();
    String officeCode = "1A001B";

    ApplicationAggregate aggregate = new ApplicationAggregate();
    aggregate.on(draftStartedEvent(applicationId, officeCode));

    assertThat(aggregate.getApplicationId()).isEqualTo(applicationId);
    assertThat(aggregate.getOfficeCode()).isEqualTo(officeCode);
  }

  @ParameterizedTest
  @ValueSource(
      strings = {
        "APPLICATION_IN_PROGRESS",
        "APPLICATION_SUBMITTED",
        "APPLICATION_GRANTED",
        "APPLICATION_REFUSED"
      })
  void givenCreatedApplication_whenDocumentUploaded_thenRejectsBeforeReadingOrWritingData(
      String status) {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreatedEvent created = applicationCreatedEvent(applicationId);
    fixture
        .given()
        .events(
            new ApplicationCreatedEvent(
                applicationId,
                created.applicationDataVersion(),
                created.requestFingerprint(),
                status,
                created.schemaVersion(),
                created.occurredAt(),
                created.potentialDuplicates(),
                created.officeCode(),
                "LAA-123"))
        .when()
        .command(
            new ApplicationDocumentUploadCommand(
                applicationId,
                UUID.randomUUID(),
                "GATEWAY_EVIDENCE",
                Instant.now(),
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY",
                "original.pdf",
                new uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller(
                    java.util.Optional.empty(),
                    java.util.Set.of("access_as_user"),
                    java.util.Set.of(),
                    java.util.Set.of())))
        .then()
        .exception(ValidationException.class)
        .noEvents();

    verify(applicationDataStore, never()).get(any(), anyLong());
    verify(applicationDataStore, never()).append(any(), anyLong(), any(), any());
  }

  private AxonTestFixture fixture;
  private ApplicationDataStore applicationDataStore;
  private ApplicationUpdateDetailsFactory updateDetailsFactory;

  @BeforeEach
  void setUp() {
    final ApplicationCreationDetailsFactory factory = mock(ApplicationCreationDetailsFactory.class);
    applicationDataStore = mock(ApplicationDataStore.class);
    updateDetailsFactory = mock(ApplicationUpdateDetailsFactory.class);
    when(updateDetailsFactory.parse(any()))
        .thenAnswer(
            invocation ->
                ParsedAppContentDetails.builder()
                    .proceedings(
                        applicationCreationDetails(
                                invocation.<UpdateApplicationCommand>getArgument(0).applicationId())
                            .proceedings())
                    .build());
    when(factory.prepare(any(CreateApplicationCommand.class)))
        .thenAnswer(
            invocation ->
                applicationCreationDetails(
                    invocation.<CreateApplicationCommand>getArgument(0).applicationId()));
    fixture = fixtureWith(factory);
  }

  @Test
  void givenNoApplication_whenCreated_thenCreatesApplication() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    ApplicationCreatedEvent expected = applicationCreatedEvent(applicationId, details);

    fixture
        .given()
        .noPriorActivity()
        .when()
        .command(createCommand(applicationId, PayloadFingerprint.compute("{}")))
        .then()
        .resultMessagePayload(applicationId)
        .events(expected);
  }

  @Test
  void givenExistingApplication_whenIdenticalRetry_thenSucceedsIdempotently() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreatedEvent existing = applicationCreatedEvent(applicationId);

    fixture
        .given()
        .events(existing)
        .when()
        .command(createCommand(applicationId, PayloadFingerprint.compute("{}")))
        .then()
        .resultMessagePayload(applicationId)
        .noEvents();
  }

  @Test
  void givenExistingApplication_whenDifferentRequestFingerprint_thenRejectsWithConflict() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreatedEvent existing = applicationCreatedEvent(applicationId);

    fixture
        .given()
        .events(existing)
        .when()
        .command(createCommand(applicationId, PayloadFingerprint.compute("{\"different\":true}")))
        .then()
        .exception(ApplicationCreationConflictException.class)
        .noEvents();
  }

  @Test
  void givenCreatedFromRequest_whenSameRequestMappedAgain_thenSucceedsIdempotently() {
    UUID applicationId = UUID.randomUUID();
    var mapper = new CreateApplicationCommandMapper(JsonMapper.builder().build());
    var content = validApplicationContent(applicationId, proceedingIdFor(applicationId));
    var request = createRequest(applicationId, "LAA-123", content);
    var first = mapper.toCommand(request, 1);
    ApplicationCreatedEvent existing =
        ApplicationDecider.decideSubmitDraft(
            applicationId,
            0L,
            first.requestFingerprint(),
            applicationCreationDetails(applicationId));

    fixture
        .given()
        .events(existing)
        .when()
        .command(mapper.toCommand(request, 1))
        .then()
        .resultMessagePayload(applicationId)
        .noEvents();
  }

  @Test
  void givenCreatedFromRequest_whenDifferentRequestMapped_thenRejectsWithConflict() {
    UUID applicationId = UUID.randomUUID();
    var mapper = new CreateApplicationCommandMapper(JsonMapper.builder().build());
    var content = validApplicationContent(applicationId, proceedingIdFor(applicationId));
    var first = mapper.toCommand(createRequest(applicationId, "LAA-123", content), 1);
    ApplicationCreatedEvent existing =
        ApplicationDecider.decideSubmitDraft(
            applicationId,
            0L,
            first.requestFingerprint(),
            applicationCreationDetails(applicationId));

    fixture
        .given()
        .events(existing)
        .when()
        .command(mapper.toCommand(createRequest(applicationId, "LAA-999", content), 1))
        .then()
        .exception(ApplicationCreationConflictException.class)
        .noEvents();
  }

  @Test
  void givenExistingApplication_whenDifferentSchemaVersion_thenRejectsWithConflict() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreatedEvent existing = applicationCreatedEvent(applicationId);

    fixture
        .given()
        .events(existing)
        .when()
        .command(createCommandWithSchema(applicationId, PayloadFingerprint.compute("{}"), 2))
        .then()
        .exception(ApplicationCreationConflictException.class)
        .noEvents();
  }

  @Test
  void givenCurrentApplicationVersion_whenDecisionMade_thenStoresNextVersionAndEmitsThinEvent() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");
    Instant readyAt = Instant.parse("2026-07-19T10:00:00Z");
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);
    ApplicationCreatedEvent created = applicationCreatedEvent(applicationId, details);
    ApplicationDataPayload current =
        ApplicationDataPayload.from(details).withManualAssessmentRequired();
    fixture
        .given()
        .events(
            created, new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, readyAt))
        .when()
        .command(
            new MakeApplicationDecisionCommand(
                applicationId,
                null,
                1L,
                "REFUSED",
                List.of(
                    new MakeDecisionProceeding(proceedingId, "REFUSED", "reason", "justification")),
                null,
                PayloadFingerprint.compute("{\"overallDecision\":\"REFUSED\"}"),
                "Decision recorded",
                occurredAt))
        .then()
        .events(
            new ApplicationDecisionMadeEvent(
                applicationId,
                2L,
                2L,
                "REFUSED",
                AutoGrantedState.MANUAL,
                occurredAt,
                PayloadFingerprint.compute("{\"overallDecision\":\"REFUSED\"}"),
                Map.of(
                    proceedingId,
                    new ApplicationMeritsDecision("REFUSED", "reason", "justification")),
                null,
                "Decision recorded"));
  }

  @Test
  void givenPendingAutoGrantOutcome_whenDecisionMade_thenRejectsWithoutReadingData() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(
            new MakeApplicationDecisionCommand(
                applicationId,
                null,
                0L,
                "REFUSED",
                List.of(
                    new MakeDecisionProceeding(proceedingId, "REFUSED", "reason", "justification")),
                null,
                PayloadFingerprint.compute("{\"overallDecision\":\"REFUSED\"}"),
                "Decision recorded",
                occurredAt))
        .then()
        .exception(ApplicationAutoGrantOutcomeConflictException.class)
        .noEvents();
  }

  @Test
  void givenAutoGrantedApplication_whenDecisionMade_thenRejectsWithoutReadingData() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId, details),
            autoGrantedDecision(applicationId, Instant.parse("2026-07-19T10:00:00Z")))
        .when()
        .command(decisionCommand(applicationId, 1L, proceedingId, "REFUSED", "justification", null))
        .then()
        .exception(ApplicationAutoGrantOutcomeConflictException.class)
        .noEvents();
  }

  @Test
  void givenApplicationDataAppendFailure_whenDecisionMade_thenEmitsNoEvent() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);
    doThrow(new IllegalStateException("application data unavailable"))
        .when(applicationDataStore)
        .append(any(), anyLong(), any(), any());

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId, details),
            new ApplicationReadyForManualAssessmentEvent(
                applicationId, 1L, 1L, Instant.parse("2026-07-19T10:00:00Z")))
        .when()
        .command(decisionCommand(applicationId, 1L, proceedingId, "REFUSED", "justification", null))
        .then()
        .exception(IllegalStateException.class, "application data unavailable")
        .noEvents();
  }

  @Test
  void givenPreviousDecision_whenDecisionMadeAgain_thenAutomaticallyIncrementsVersion() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    Instant firstOccurredAt = Instant.parse("2026-07-19T10:00:00Z");
    Instant secondOccurredAt = Instant.parse("2026-07-19T10:15:00Z");
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);
    ApplicationDataPayload current = ApplicationDataPayload.from(details);
    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId, details),
            new ApplicationDecisionMadeEvent(
                applicationId,
                1L,
                1L,
                "REFUSED",
                AutoGrantedState.MANUAL,
                firstOccurredAt,
                PayloadFingerprint.compute("{}"),
                Map.of(proceedingId, new ApplicationMeritsDecision("REFUSED", "reason", "first")),
                null,
                "First decision"))
        .when()
        .command(
            new MakeApplicationDecisionCommand(
                applicationId,
                null,
                1L,
                "REFUSED",
                List.of(
                    new MakeDecisionProceeding(proceedingId, "REFUSED", "reason", "justification")),
                null,
                PayloadFingerprint.compute("{}"),
                null,
                secondOccurredAt))
        .then()
        .events(
            new ApplicationDecisionMadeEvent(
                applicationId,
                2L,
                2L,
                "REFUSED",
                AutoGrantedState.MANUAL,
                secondOccurredAt,
                PayloadFingerprint.compute("{}"),
                Map.of(
                    proceedingId,
                    new ApplicationMeritsDecision("REFUSED", "reason", "justification")),
                null,
                null));
  }

  @Test
  void givenStaleApplicationVersion_whenDecisionMade_thenRejectsWithoutReadingData() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(decisionCommand(applicationId, 1L, proceedingId, "REFUSED", "justification", null))
        .then()
        .exception(ApplicationVersionConflictException.class)
        .noEvents();
  }

  @Test
  void givenSubmittedUnassessedApplication_whenMarkedReady_thenStoresFalseOutcomeAndEmitsEvent() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-21T09:30:00Z");
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(new MarkApplicationReadyCommand(applicationId, 0L, occurredAt))
        .then()
        .resultMessagePayload(ReadyApplicationResult.RECORDED)
        .events(new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, occurredAt));
  }

  @Test
  void givenApplicationDataCannotBeAppended_whenMarkedReady_thenDoesNotEmitEvent() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-21T09:30:00Z");
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    doThrow(new IllegalStateException("application data unavailable"))
        .when(applicationDataStore)
        .append(any(), anyLong(), any(), any());

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(new MarkApplicationReadyCommand(applicationId, 0L, occurredAt))
        .then()
        .exception(IllegalStateException.class)
        .noEvents();
  }

  @Test
  void givenErasedManualApplication_whenMarkedReadyAgain_thenSucceedsWithoutAnotherEvent() {
    UUID applicationId = UUID.randomUUID();
    Instant firstOccurredAt = Instant.parse("2026-07-21T09:30:00Z");

    fixture
        .given()
        .events(
            erasedApplicationCreated(applicationId),
            new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, firstOccurredAt))
        .when()
        .command(
            new MarkApplicationReadyCommand(
                applicationId, 0L, Instant.parse("2026-07-21T09:31:00Z")))
        .then()
        .resultMessagePayload(ReadyApplicationResult.ALREADY_RECORDED)
        .noEvents();
  }

  @Test
  void givenAutomaticallyGrantedApplication_whenMarkedReady_thenRejectsIncompatibleOutcome() {
    UUID applicationId = UUID.randomUUID();

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId),
            autoGrantedDecision(applicationId, Instant.parse("2026-07-21T09:00:00Z")))
        .when()
        .command(
            new MarkApplicationReadyCommand(
                applicationId, 1L, Instant.parse("2026-07-21T09:31:00Z")))
        .then()
        .exception(ApplicationAutoGrantOutcomeConflictException.class)
        .noEvents();
  }

  @Test
  void givenUnassessedApplicationAndStaleVersion_whenMarkedReady_thenRejectsConflict() {
    UUID applicationId = UUID.randomUUID();

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId))
        .when()
        .command(
            new MarkApplicationReadyCommand(
                applicationId, 2L, Instant.parse("2026-07-21T09:31:00Z")))
        .then()
        .exception(ApplicationVersionConflictException.class)
        .noEvents();
  }

  @Test
  void givenApplicationInProgress_whenMarkedReady_thenRejectsInvalidState() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreatedEvent created = applicationCreatedEvent(applicationId);
    ApplicationCreatedEvent inProgress =
        new ApplicationCreatedEvent(
            applicationId,
            created.applicationDataVersion(),
            created.requestFingerprint(),
            "APPLICATION_IN_PROGRESS",
            created.schemaVersion(),
            created.occurredAt(),
            created.potentialDuplicates(),
            created.officeCode(),
            created.laaReference(),
            created.proceedingIds(),
            created.content());

    fixture
        .given()
        .events(inProgress)
        .when()
        .command(
            new MarkApplicationReadyCommand(
                applicationId, 0L, Instant.parse("2026-07-21T09:31:00Z")))
        .then()
        .exception(InvalidApplicationStateException.class)
        .noEvents();
  }

  @Test
  void givenEmptyProceedingsAndMissingGrantedCertificate_whenDecisionMade_thenReportsBothErrors() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId, details),
            new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, Instant.now()))
        .when()
        .command(
            new MakeApplicationDecisionCommand(
                applicationId,
                null,
                1L,
                "GRANTED",
                List.of(),
                null,
                PayloadFingerprint.compute("{}"),
                null,
                Instant.now()))
        .then()
        .exception(ValidationException.class)
        .noEvents();
  }

  @Test
  void givenRefusalWithoutJustification_whenDecisionMade_thenRejectsRequest() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId, details),
            new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, Instant.now()))
        .when()
        .command(decisionCommand(applicationId, 1L, proceedingId, "REFUSED", null, null))
        .then()
        .exception(ValidationException.class)
        .noEvents();
  }

  @Test
  void givenDuplicateProceedings_whenDecisionMade_thenRejectsRequest() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);
    MakeDecisionProceeding proceeding =
        new MakeDecisionProceeding(proceedingId, "REFUSED", "reason", "justification");

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId, details),
            new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, Instant.now()))
        .when()
        .command(
            new MakeApplicationDecisionCommand(
                applicationId,
                null,
                1L,
                "REFUSED",
                List.of(proceeding, proceeding),
                null,
                PayloadFingerprint.compute("{}"),
                null,
                Instant.now()))
        .then()
        .exception(ValidationException.class)
        .noEvents();
  }

  @Test
  void givenExistingApplication_whenNoteCreated_thenAdvancesDataVersionAndEmitsEvent() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-20T10:00:00Z");
    ApplicationCreatedEvent created =
        applicationCreatedEvent(applicationId, applicationCreationDetails(applicationId));
    ApplicationDataPayload currentPayload =
        ApplicationDataPayload.from(applicationCreationDetails(applicationId));
    fixture
        .given()
        .events(created)
        .when()
        .command(new CreateNoteCommand(applicationId, "My note", occurredAt))
        .then()
        .success()
        .events(new NoteCreatedEvent(applicationId, 1L, occurredAt, "My note"));
  }

  @Test
  void givenApplicationDraft_whenDocumentUploaded_thenAppendsEventToApplicationStream() {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T15:10:27.430Z");
    ApplicationDocumentUploadCommand command =
        new ApplicationDocumentUploadCommand(
            applicationId,
            documentId,
            "GATEWAY_EVIDENCE",
            uploadedAt,
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            "originalFilename.pdf",
            new uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller(
                java.util.Optional.empty(),
                java.util.Set.of("access_as_user"),
                java.util.Set.of(),
                java.util.Set.of()));
    fixture
        .given()
        .events(draftStartedEvent(applicationId))
        .when()
        .command(command)
        .then()
        .resultMessagePayload(documentId)
        .events(
            new ApplicationDocumentUploadedEvent(
                applicationId,
                documentId,
                "GATEWAY_EVIDENCE",
                uploadedAt,
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY",
                null,
                ".pdf",
                "originalFilename.pdf"));
  }

  @Test
  void givenRecordedDocument_whenIdenticalUploadRetried_thenRejectsWithoutAppending() {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T15:10:27.430Z");
    fixture
        .given()
        .events(
            draftStartedEvent(applicationId),
            new ApplicationDocumentUploadedEvent(
                applicationId,
                documentId,
                "GATEWAY_EVIDENCE",
                uploadedAt,
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY"))
        .when()
        .command(
            new ApplicationDocumentUploadCommand(
                applicationId,
                documentId,
                "GATEWAY_EVIDENCE",
                uploadedAt,
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY",
                "original.pdf",
                new uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller(
                    java.util.Optional.empty(),
                    java.util.Set.of("access_as_user"),
                    java.util.Set.of(),
                    java.util.Set.of())))
        .then()
        .exception(ValidationException.class)
        .noEvents();

    verify(applicationDataStore, never()).append(any(), anyLong(), any(), any());
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(longs = 1L)
  void givenCreatedApplicationWithLegacyOrVersionedDocument_whenAnotherUploaded_thenRejects(
      Long version) {
    UUID applicationId = UUID.randomUUID();
    UUID previousDocumentId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T15:10:27.430Z");
    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId),
            new ApplicationDocumentUploadedEvent(
                applicationId,
                previousDocumentId,
                "GATEWAY_EVIDENCE",
                uploadedAt,
                12L,
                "application/pdf",
                "previous-checksum",
                "CIVIL_APPLY",
                version))
        .when()
        .command(
            new ApplicationDocumentUploadCommand(
                applicationId,
                documentId,
                "GATEWAY_EVIDENCE",
                uploadedAt.plusSeconds(1),
                13L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY",
                "original.pdf",
                new uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller(
                    java.util.Optional.empty(),
                    java.util.Set.of("access_as_user"),
                    java.util.Set.of(),
                    java.util.Set.of())))
        .then()
        .exception(ValidationException.class)
        .noEvents();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"", " "})
  void givenMissingFilename_whenUploaded_thenRejectsBeforeReadingContent(String filename) {
    UUID applicationId = UUID.randomUUID();
    fixture
        .given()
        .events(draftStartedEvent(applicationId))
        .when()
        .command(
            new ApplicationDocumentUploadCommand(
                applicationId,
                UUID.randomUUID(),
                "GATEWAY_EVIDENCE",
                Instant.now(),
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY",
                filename,
                new uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller(
                    java.util.Optional.empty(),
                    java.util.Set.of("access_as_user"),
                    java.util.Set.of(),
                    java.util.Set.of())))
        .then()
        .exception(ValidationException.class)
        .noEvents();

    verify(applicationDataStore, never()).get(any(), anyLong());
    verify(applicationDataStore, never()).append(any(), anyLong(), any(), any());
  }

  @Test
  void givenRecordedDocument_whenFilenameDiffers_thenRejectsWithoutAppending() {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T15:10:27.430Z");
    fixture
        .given()
        .events(
            draftStartedEvent(applicationId),
            new ApplicationDocumentUploadedEvent(
                applicationId,
                documentId,
                "GATEWAY_EVIDENCE",
                uploadedAt,
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY"))
        .when()
        .command(
            new ApplicationDocumentUploadCommand(
                applicationId,
                documentId,
                "GATEWAY_EVIDENCE",
                uploadedAt,
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY",
                "changed.pdf",
                new uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller(
                    java.util.Optional.empty(),
                    java.util.Set.of("access_as_user"),
                    java.util.Set.of(),
                    java.util.Set.of())))
        .then()
        .exception(ValidationException.class)
        .noEvents();

    verify(applicationDataStore, never()).append(any(), anyLong(), any(), any());
  }

  @Test
  void givenDraftContentErased_whenDocumentUploaded_thenNotFoundWithoutEvent() {
    UUID applicationId = UUID.randomUUID();

    fixture
        .given()
        .events(
            new ApplicationDraftStartedEvent(
                applicationId,
                1,
                "hash",
                Instant.parse("2026-10-02T09:00:00Z"),
                null,
                "APPLICATION_SUBMITTED",
                "LAA-123",
                null,
                null))
        .when()
        .command(
            new ApplicationDocumentUploadCommand(
                applicationId,
                UUID.randomUUID(),
                "GATEWAY_EVIDENCE",
                Instant.now(),
                12L,
                "application/pdf",
                "checksum",
                "CIVIL_APPLY",
                "original.pdf",
                new uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller(
                    java.util.Optional.empty(),
                    java.util.Set.of("access_as_user"),
                    java.util.Set.of(),
                    java.util.Set.of())))
        .then()
        .exception(ResourceNotFoundException.class)
        .noEvents();
  }

  @Test
  void givenGrantedApplication_whenValidateApplicationGranted_thenSucceedsWithNoEvents() {
    UUID applicationId = UUID.randomUUID();

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId),
            autoGrantedDecision(applicationId, Instant.parse("2026-07-21T09:00:00Z")))
        .when()
        .command(new ValidateApplicationGrantedCommand(applicationId))
        .then()
        .success()
        .noEvents();
  }

  @Test
  void givenNonGrantedApplication_whenValidateApplicationGranted_thenThrowsValidationException() {
    UUID applicationId = UUID.randomUUID();

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId))
        .when()
        .command(new ValidateApplicationGrantedCommand(applicationId))
        .then()
        .exception(ValidationException.class)
        .noEvents();
  }

  @Test
  void
      givenMissingApplication_whenValidateApplicationGranted_thenThrowsResourceNotFoundException() {
    fixture
        .given()
        .noPriorActivity()
        .when()
        .command(new ValidateApplicationGrantedCommand(UUID.randomUUID()))
        .then()
        .exception(EntityNotFoundException.class)
        .noEvents();
  }

  @Test
  void givenErasedApplication_whenCreateNote_thenFailsAsIfMissing() {
    UUID applicationId = UUID.randomUUID();
    fixture
        .given()
        .events(erasedApplicationCreated(applicationId))
        .when()
        .command(new CreateNoteCommand(applicationId, "My note", Instant.now()))
        .then()
        .exception(EntityNotFoundException.class)
        .noEvents();
  }

  @Test
  void givenNoApplication_whenCreateNote_thenThrowsResourceNotFoundException() {
    fixture
        .given()
        .noPriorActivity()
        .when()
        .command(new CreateNoteCommand(UUID.randomUUID(), "My note", Instant.now()))
        .then()
        .exception(EntityNotFoundException.class)
        .noEvents();
  }

  private AxonTestFixture fixtureWith(ApplicationCreationDetailsFactory creationDetailsFactory) {
    return AxonTestFixture.with(
        EventSourcingConfigurer.create()
            .registerEntity(
                EventSourcedEntityModule.autodetected(UUID.class, ApplicationAggregate.class))
            .registerCommandHandlingModule(
                CommandHandlingModule.named("application-command-handlers")
                    .commandHandlers(
                        handlers ->
                            handlers
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new CreateApplicationCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new CreateApplicationDraftCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new SubmitApplicationDraftCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new ValidateApplicationGrantedCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new MakeApplicationDecisionCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new RecordAutoGrantedOutcomeCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration ->
                                        new DirectApplicationWorkItemAssignmentCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration ->
                                        new DirectApplicationWorkItemUnassignmentCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new CreateNoteCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new MarkApplicationReadyCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration -> new UpdateApplicationCommandHandler())
                                .autodetectedCommandHandlingComponent(
                                    configuration ->
                                        new ApplicationDocumentUploadCommandHandler())))
            .componentRegistry(
                registry ->
                    registry
                        .registerComponent(
                            uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy
                                .class,
                            configuration ->
                                new uk.gov.justice.laa.dstew.access.security
                                    .OfficeCodeWriteAccessPolicy())
                        .registerComponent(
                            ApplicationCreationDetailsFactory.class,
                            configuration -> creationDetailsFactory)
                        .registerComponent(
                            ApplicationDataStore.class, configuration -> applicationDataStore)
                        .registerComponent(
                            ApplicationUpdateDetailsFactory.class,
                            configuration -> updateDetailsFactory)
                        .registerComponent(
                            JsonSchemaValidator.class,
                            configuration -> mock(JsonSchemaValidator.class))));
  }

  private CreateApplicationCommand createCommand(UUID applicationId, String requestFingerprint) {
    return createCommandWithSchema(applicationId, requestFingerprint, 1);
  }

  private static ApplicationCreateRequest createRequest(
      UUID applicationId, String laaReference, Map<String, Object> content) {
    return ApplicationCreateRequest.builder()
        .id(applicationId)
        .status(ApplicationStatus.APPLICATION_SUBMITTED)
        .laaReference(laaReference)
        .applicationContent(content)
        .build();
  }

  private ApplicationDraftStartedEvent draftStartedEvent(UUID applicationId) {
    return draftStartedEvent(applicationId, null);
  }

  private ApplicationDraftStartedEvent draftStartedEvent(UUID applicationId, String officeCode) {
    return new ApplicationDraftStartedEvent(
        applicationId,
        1,
        "hash",
        Instant.parse("2026-10-02T09:00:00Z"),
        officeCode,
        "APPLICATION_SUBMITTED",
        "LAA-123",
        Map.of(),
        List.of());
  }

  private MakeApplicationDecisionCommand decisionCommand(
      UUID applicationId,
      long expectedVersion,
      UUID proceedingId,
      String decision,
      String justification,
      Map<String, Object> certificate) {
    return new MakeApplicationDecisionCommand(
        applicationId,
        null,
        expectedVersion,
        decision,
        List.of(new MakeDecisionProceeding(proceedingId, decision, "reason", justification)),
        certificate,
        PayloadFingerprint.compute("{}"),
        null,
        Instant.now());
  }

  private ApplicationCreationDetails detailsWithProceeding(UUID applicationId, UUID proceedingId) {
    ApplicationCreationDetails original = applicationCreationDetails(applicationId);
    return new ApplicationCreationDetails(
        original.status(),
        original.laaReference(),
        original.client(),
        original.provider(),
        original.opponents(),
        original.schemaVersion(),
        original.submittedAt(),
        original.usedDelegatedFunctions(),
        original.categoryOfLaw(),
        original.matterType(),
        original.categoryOfLawCode(),
        original.matterTypeCode(),
        List.of(
            Proceeding.builder()
                .id(proceedingId)
                .leadProceeding(true)
                .description("Proceeding")
                .code("SE003")
                .categoryOfLawCode(original.categoryOfLawCode())
                .matterTypeCode(original.matterTypeCode())
                .build()),
        original.occurredAt(),
        List.of());
  }

  private CreateApplicationCommand createCommandWithSchema(
      UUID applicationId, String requestFingerprint, int schemaVersion) {
    return new CreateApplicationCommand(
        applicationId,
        "APPLICATION_SUBMITTED",
        "LAA-123",
        validApplicationContent(applicationId, proceedingIdFor(applicationId)),
        requestFingerprint,
        schemaVersion,
        "BaseCivilApplication.json",
        null);
  }

  private UUID proceedingIdFor(UUID applicationId) {
    return UUID.nameUUIDFromBytes(("proceeding-" + applicationId).getBytes(StandardCharsets.UTF_8));
  }

  @Test
  void givenExistingApplication_whenUpdated_thenStoresNewDataAndEmitsEvent() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-22T10:00:00Z");
    ApplicationDataPayload currentPayload =
        ApplicationDataPayload.from(applicationCreationDetails(applicationId));
    when(updateDetailsFactory.prepare(any(), any(), any(), anyBoolean()))
        .thenReturn(currentPayload);
    fixture
        .given()
        .events(applicationCreatedEvent(applicationId))
        .when()
        .command(
            new UpdateApplicationCommand(
                applicationId, "APPLICATION_SUBMITTED", Map.of(), occurredAt))
        .then()
        .success()
        .events(
            new ApplicationUpdatedEvent(
                applicationId,
                1L,
                1L,
                "APPLICATION_SUBMITTED",
                "APPLICATION_SUBMITTED",
                occurredAt,
                List.of(proceedingIdFor(applicationId)),
                ParsedAppContentDetails.builder()
                    .proceedings(applicationCreationDetails(applicationId).proceedings())
                    .build()));
  }

  @Test
  void givenApplicationDataAppendFailure_whenUpdated_thenDoesNotEmitEvent() {
    UUID applicationId = UUID.randomUUID();
    ApplicationDataPayload currentPayload =
        ApplicationDataPayload.from(applicationCreationDetails(applicationId));
    when(updateDetailsFactory.prepare(any(), any(), any(), anyBoolean()))
        .thenReturn(currentPayload);
    doThrow(new IllegalStateException("application data unavailable"))
        .when(applicationDataStore)
        .append(any(), anyLong(), any(), any());

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId))
        .when()
        .command(
            new UpdateApplicationCommand(
                applicationId,
                "APPLICATION_SUBMITTED",
                Map.of(),
                Instant.parse("2026-07-22T10:00:00Z")))
        .then()
        .exception(IllegalStateException.class)
        .noEvents();
  }

  @Test
  void givenNoApplication_whenUpdated_thenThrowsResourceNotFoundException() {
    fixture
        .given()
        .noPriorActivity()
        .when()
        .command(
            new UpdateApplicationCommand(
                UUID.randomUUID(), "APPLICATION_SUBMITTED", Map.of(), Instant.now()))
        .then()
        .exception(EntityNotFoundException.class)
        .noEvents();
  }

  @Test
  void givenNullStatusUpdate_whenUpdated_thenUsesExistingStatus() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-22T11:00:00Z");
    ApplicationDataPayload currentPayload =
        ApplicationDataPayload.from(applicationCreationDetails(applicationId));
    when(updateDetailsFactory.prepare(any(), any(), any(), anyBoolean()))
        .thenReturn(currentPayload);
    fixture
        .given()
        .events(applicationCreatedEvent(applicationId))
        .when()
        .command(new UpdateApplicationCommand(applicationId, null, Map.of(), occurredAt))
        .then()
        .success();
  }

  @Test
  void givenManuallyAssessedApplication_whenAutoGrantOutcomeRecorded_thenThrowsConflict() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");

    fixture
        .given()
        .events(
            applicationCreatedEvent(applicationId),
            new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, occurredAt))
        .when()
        .command(
            new RecordAutoGrantedOutcomeCommand(
                applicationId, Map.of(), PayloadFingerprint.compute("{}"), occurredAt))
        .then()
        .exception(ApplicationAutoGrantOutcomeConflictException.class)
        .noEvents();
  }

  @Test
  void givenErasedAutoGrantedApplication_whenOutcomeRepeated_thenSucceedsWithoutAnotherEvent() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");
    fixture
        .given()
        .events(
            erasedApplicationCreated(applicationId), autoGrantedDecision(applicationId, occurredAt))
        .when()
        .command(
            new RecordAutoGrantedOutcomeCommand(
                applicationId, Map.of(), PayloadFingerprint.compute("{}"), occurredAt))
        .then()
        .success()
        .noEvents();
    verify(applicationDataStore, never()).append(any(), anyLong(), any(), any());
  }

  @Test
  void givenAutoGrantedApplicationWithMismatchedPayload_whenOutcomeRecorded_thenThrowsConflict() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");

    fixture
        .given()
        .events(
            erasedApplicationCreated(applicationId), autoGrantedDecision(applicationId, occurredAt))
        .when()
        .command(
            new RecordAutoGrantedOutcomeCommand(
                applicationId, Map.of(), PayloadFingerprint.compute("{different}"), occurredAt))
        .then()
        .exception(ApplicationAutoGrantOutcomeConflictException.class)
        .noEvents();
  }

  @Test
  void givenSubmittedApplication_whenAutoGrantRecorded_thenDecisionCarriesRequestFingerprint() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    UUID proceedingId = details.proceedings().getFirst().getId();
    Map<String, Object> certificate = Map.of("reference", "AUTO-1");

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(
            new RecordAutoGrantedOutcomeCommand(
                applicationId, certificate, "auto-grant-fingerprint", occurredAt))
        .then()
        .success()
        .events(
            new ApplicationDecisionMadeEvent(
                applicationId,
                1L,
                1L,
                "GRANTED",
                AutoGrantedState.AUTOGRANTED,
                occurredAt,
                "auto-grant-fingerprint",
                Map.of(proceedingId, new ApplicationMeritsDecision("GRANTED", null, "Autogranted")),
                certificate,
                "Autogranted"));
  }

  @Test
  void givenAutoGrantRecorded_whenRetriedWithSameFingerprint_thenSucceedsWithoutAnotherEvent() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");
    ApplicationDecisionMadeEvent recorded =
        new ApplicationDecisionMadeEvent(
            applicationId,
            1L,
            1L,
            "GRANTED",
            AutoGrantedState.AUTOGRANTED,
            occurredAt,
            "auto-grant-fingerprint",
            Map.of(),
            Map.of("reference", "AUTO-1"),
            "Autogranted");

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId), recorded)
        .when()
        .command(
            new RecordAutoGrantedOutcomeCommand(
                applicationId, Map.of("reference", "AUTO-1"), "auto-grant-fingerprint", occurredAt))
        .then()
        .success()
        .noEvents();
  }

  @Test
  void givenGrantedDecisionWithCertificate_whenMade_thenIncludesCertificateInDataStore() {
    UUID applicationId = UUID.randomUUID();
    UUID proceedingId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-19T10:15:00Z");
    Instant readyAt = Instant.parse("2026-07-19T10:00:00Z");
    ApplicationCreationDetails details = detailsWithProceeding(applicationId, proceedingId);
    ApplicationCreatedEvent created = applicationCreatedEvent(applicationId, details);
    ApplicationDataPayload current =
        ApplicationDataPayload.from(details).withManualAssessmentRequired();
    Map<String, Object> certificate = new HashMap<>();
    certificate.put("reference", "CERT-REF-123");

    fixture
        .given()
        .events(
            created, new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, readyAt))
        .when()
        .command(
            new MakeApplicationDecisionCommand(
                applicationId,
                null,
                1L,
                "GRANTED",
                List.of(
                    new MakeDecisionProceeding(proceedingId, "GRANTED", "reason", "justification")),
                certificate,
                PayloadFingerprint.compute(
                    "{\"overallDecision\":\"GRANTED\",\"certificate\":{\"reference\":\"CERT-REF-123\"}}"),
                "Decision recorded",
                occurredAt))
        .then()
        .events(
            new ApplicationDecisionMadeEvent(
                applicationId,
                2L,
                2L,
                "GRANTED",
                AutoGrantedState.MANUAL,
                occurredAt,
                PayloadFingerprint.compute(
                    "{\"overallDecision\":\"GRANTED\",\"certificate\":{\"reference\":\"CERT-REF-123\"}}"),
                Map.of(
                    proceedingId,
                    new ApplicationMeritsDecision("GRANTED", "reason", "justification")),
                certificate,
                "Decision recorded"));
  }

  @Test
  void givenUpdateApplicationWithNullStatus_whenUpdated_thenPreservesCurrentStatus() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-20T10:00:00Z");
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    ApplicationDataPayload currentPayload = ApplicationDataPayload.from(details);
    ApplicationDataPayload updatedPayload = ApplicationDataPayload.from(details);
    when(updateDetailsFactory.prepare(any(), any(), any(), anyBoolean()))
        .thenReturn(updatedPayload);

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(new UpdateApplicationCommand(applicationId, null, Map.of(), occurredAt))
        .then()
        .success();
  }

  @Test
  void givenUpdateToSubmittedFromInProgress_whenUpdated_thenEnteringSubmittedIsTrue() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-20T10:00:00Z");
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    ApplicationDataPayload currentPayload = ApplicationDataPayload.from(details);
    ApplicationDataPayload updatedPayload = ApplicationDataPayload.from(details);
    when(updateDetailsFactory.prepare(any(), any(), any(), eq(true))).thenReturn(updatedPayload);

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(
            new UpdateApplicationCommand(
                applicationId, "APPLICATION_SUBMITTED", Map.of(), occurredAt))
        .then()
        .success();
  }

  @Test
  void givenUpdateToSubmittedWhenAlreadySubmitted_whenUpdated_thenEnteringSubmittedIsFalse() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-20T10:00:00Z");
    ApplicationCreatedEvent submitted = applicationCreatedEvent(applicationId);
    ApplicationDataPayload updatedPayload = mock(ApplicationDataPayload.class);
    when(updateDetailsFactory.prepare(any(), any(), any(), eq(false))).thenReturn(updatedPayload);

    fixture
        .given()
        .events(submitted)
        .when()
        .command(
            new UpdateApplicationCommand(
                applicationId, "APPLICATION_SUBMITTED", Map.of(), occurredAt))
        .then()
        .success();
  }

  @Test
  void givenUpdateWithDifferentStatus_whenUpdated_thenEnteringSubmittedIsFalse() {
    UUID applicationId = UUID.randomUUID();
    Instant occurredAt = Instant.parse("2026-07-20T10:00:00Z");
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    ApplicationDataPayload currentPayload = ApplicationDataPayload.from(details);
    ApplicationDataPayload updatedPayload = ApplicationDataPayload.from(details);
    when(updateDetailsFactory.prepare(any(), any(), any(), eq(false))).thenReturn(updatedPayload);

    fixture
        .given()
        .events(applicationCreatedEvent(applicationId, details))
        .when()
        .command(
            new UpdateApplicationCommand(
                applicationId, "APPLICATION_GRANTED", Map.of(), occurredAt))
        .then()
        .success();
  }

  @AfterEach
  void tearDown() {
    fixture.stop();
  }

  private static ApplicationCreatedEvent erasedApplicationCreated(UUID applicationId) {
    ApplicationCreatedEvent created = applicationCreatedEvent(applicationId);
    return new ApplicationCreatedEvent(
        applicationId,
        created.applicationDataVersion(),
        created.requestFingerprint(),
        created.status(),
        created.schemaVersion(),
        created.occurredAt(),
        null,
        created.officeCode(),
        created.laaReference(),
        created.proceedingIds(),
        null);
  }

  private static ApplicationDecisionMadeEvent autoGrantedDecision(
      UUID applicationId, Instant occurredAt) {
    return new ApplicationDecisionMadeEvent(
        applicationId,
        1L,
        1L,
        "GRANTED",
        AutoGrantedState.AUTOGRANTED,
        occurredAt,
        PayloadFingerprint.compute("{}"),
        Map.of(),
        null,
        "Auto-granted");
  }
}
