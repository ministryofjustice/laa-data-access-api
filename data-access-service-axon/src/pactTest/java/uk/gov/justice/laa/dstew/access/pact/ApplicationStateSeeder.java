package uk.gov.justice.laa.dstew.access.pact;

import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.pact.PactApplicationFixtures.applicationDraft;
import static uk.gov.justice.laa.dstew.access.pact.PactApplicationFixtures.submittedApplication;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;
import uk.gov.justice.laa.dstew.access.command.application.decision.MakeApplicationDecisionUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkApplicationCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkApplicationUseCase;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkType;
import uk.gov.justice.laa.dstew.access.command.application.note.CreateNoteUseCase;
import uk.gov.justice.laa.dstew.access.command.application.ready.MarkApplicationReadyCommand;
import uk.gov.justice.laa.dstew.access.command.application.ready.RecordAutoGrantOutcomeUseCase;
import uk.gov.justice.laa.dstew.access.command.worklist.assign.AssignWorkItemCommand;
import uk.gov.justice.laa.dstew.access.command.worklist.assign.AssignWorkItemUseCase;
import uk.gov.justice.laa.dstew.access.controller.application.AutoGrantOutcomeCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.CreateNoteCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.MakeDecisionCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.SaveApplicationDraftCommandMapper;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.AutoGrantedOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest;
import uk.gov.justice.laa.dstew.access.model.CreateNoteRequest;
import uk.gov.justice.laa.dstew.access.model.DecisionStatus;
import uk.gov.justice.laa.dstew.access.model.ManualOutcomeRequest;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationNotesResult;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationSubmissionProjectedQuery;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsQuery;
import uk.gov.justice.laa.dstew.access.query.application.FindAllApplicationsResult;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationByIdQuery;
import uk.gov.justice.laa.dstew.access.query.application.FindNotesForApplicationQuery;
import uk.gov.justice.laa.dstew.access.query.utils.security.UnrestrictedReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.worklist.WorkListItemReadModel;
import uk.gov.justice.laa.dstew.access.query.worklist.WorkListItemReadRepository;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.testutils.AuthenticatedCallerFixture;
import uk.gov.justice.laa.dstew.access.testutils.GeneratedRequestFactory;
import uk.gov.justice.laa.dstew.access.testutils.SubmittedApplicationFixture;

/**
 * Puts applications into known lifecycle states by dispatching real commands through the real use
 * cases, then waiting for the projections that serve the replayed request.
 *
 * <p>Every method is idempotent and ordered: it inspects the current read model, performs only the
 * steps that are missing, and waits for each one before returning. A state may therefore call the
 * same method repeatedly, and several states may build on the same earlier steps, without conflict.
 *
 * <p>Commands that identify the acting caseworker are built here with {@link
 * PactIds#DEV_CASEWORKER} rather than through the HTTP mappers, because the mappers read the OID
 * from a JWT and state handlers run outside any HTTP request.
 */
class ApplicationStateSeeder {

  static final Duration PROJECTION_WAIT = Duration.ofSeconds(30);
  static final Duration POLL_INTERVAL = Duration.ofMillis(50);
  private static final AuthenticatedCaller PACT_CALLER =
      new AuthenticatedCaller(Optional.empty(), Set.of("access_as_user"), Set.of(), Set.of());

  private final QueryGateway queryGateway;
  private final WorkListItemReadRepository workListItemReadRepository;
  private final RecordAutoGrantOutcomeUseCase recordAutoGrantOutcomeUseCase;
  private final AssignWorkItemUseCase assignWorkItemUseCase;
  private final MakeApplicationDecisionUseCase makeApplicationDecisionUseCase;
  private final CreateNoteUseCase createNoteUseCase;
  private final LinkApplicationUseCase linkApplicationUseCase;
  private final AutoGrantOutcomeCommandMapper autoGrantOutcomeCommandMapper;
  private final MakeDecisionCommandMapper makeDecisionCommandMapper;
  private final CreateNoteCommandMapper createNoteCommandMapper;
  private final CreateApplicationDraftUseCase createApplicationDraftUseCase;
  private final SubmitApplicationDraftUseCase submitApplicationDraftUseCase;
  private final SaveApplicationDraftCommandMapper saveApplicationDraftCommandMapper;
  private final GeneratedRequestFactory requestFactory = new GeneratedRequestFactory("pact");

  ApplicationStateSeeder(
      QueryGateway queryGateway,
      WorkListItemReadRepository workListItemReadRepository,
      RecordAutoGrantOutcomeUseCase recordAutoGrantOutcomeUseCase,
      AssignWorkItemUseCase assignWorkItemUseCase,
      MakeApplicationDecisionUseCase makeApplicationDecisionUseCase,
      CreateNoteUseCase createNoteUseCase,
      LinkApplicationUseCase linkApplicationUseCase,
      AutoGrantOutcomeCommandMapper autoGrantOutcomeCommandMapper,
      MakeDecisionCommandMapper makeDecisionCommandMapper,
      CreateNoteCommandMapper createNoteCommandMapper,
      CreateApplicationDraftUseCase createApplicationDraftUseCase,
      SubmitApplicationDraftUseCase submitApplicationDraftUseCase,
      SaveApplicationDraftCommandMapper saveApplicationDraftCommandMapper) {
    this.queryGateway = queryGateway;
    this.workListItemReadRepository = workListItemReadRepository;
    this.recordAutoGrantOutcomeUseCase = recordAutoGrantOutcomeUseCase;
    this.assignWorkItemUseCase = assignWorkItemUseCase;
    this.makeApplicationDecisionUseCase = makeApplicationDecisionUseCase;
    this.createNoteUseCase = createNoteUseCase;
    this.linkApplicationUseCase = linkApplicationUseCase;
    this.autoGrantOutcomeCommandMapper = autoGrantOutcomeCommandMapper;
    this.makeDecisionCommandMapper = makeDecisionCommandMapper;
    this.createNoteCommandMapper = createNoteCommandMapper;
    this.createApplicationDraftUseCase = createApplicationDraftUseCase;
    this.submitApplicationDraftUseCase = submitApplicationDraftUseCase;
    this.saveApplicationDraftCommandMapper = saveApplicationDraftCommandMapper;
  }

  /**
   * A brand-new draft under a generated identifier: in its aggregate, which is what submit and
   * document upload look up, and in the application projection. Every call creates another one, so
   * nothing an earlier interaction did can be observed. A draft is not returned by GET application
   * by id until it is submitted.
   */
  UUID newDraft() {
    UUID applicationId = UUID.randomUUID();
    String referenceSuffix = applicationId.toString().substring(0, 4).toUpperCase();
    CreateApplicationDraftRequest request =
        applicationDraft(applicationId, "LAA-REF-D" + referenceSuffix, "Dee", "Draft");
    AuthenticatedCaller draftCaller =
        AuthenticatedCallerFixture.providerForOffice(officeCode(request.getApplicationContent()));
    createApplicationDraftUseCase.execute(
        saveApplicationDraftCommandMapper.toCreateCommand(request, 1, draftCaller));
    await()
        .atMost(PROJECTION_WAIT)
        .pollInterval(POLL_INTERVAL)
        .until(() -> draftExists(applicationId));
    return applicationId;
  }

  private String officeCode(Map<String, Object> applicationContent) {
    return (String) ((Map<?, ?>) applicationContent.get("provider")).get("officeCode");
  }

  boolean draftExists(UUID applicationId) {
    return queryGateway.query(new ApplicationDraftExistsQuery(applicationId), Boolean.class).join();
  }

  /**
   * A brand-new submitted application under a generated identifier: auto-grant outcome still
   * pending, application version 0, in no linked group. Every call creates another one, so a
   * request that links it cannot affect any other interaction in the run.
   */
  UUID newSubmitted() {
    UUID applicationId = UUID.randomUUID();
    String referenceSuffix = applicationId.toString().substring(0, 4).toUpperCase();
    ensureSubmitted(
        submittedApplication(applicationId, "LAA-REF-N" + referenceSuffix, "Noa", "Newman"));
    return applicationId;
  }

  /** Submitted, auto-grant outcome still pending. Application version 0. */
  ApplicationReadModel ensureSubmitted(ApplicationCreateRequest request) {
    ApplicationReadModel existing = find(request.getId());
    if (existing != null) {
      return existing;
    }
    SubmittedApplicationFixture.create(
        createApplicationDraftUseCase,
        submitApplicationDraftUseCase,
        saveApplicationDraftCommandMapper,
        request);
    // Reads come from the aggregate at once; list states also need the projection to catch up.
    await()
        .atMost(PROJECTION_WAIT)
        .pollInterval(POLL_INTERVAL)
        .until(
            () ->
                queryGateway
                    .query(new ApplicationSubmissionProjectedQuery(request.getId()), Boolean.class)
                    .join(),
            Boolean.TRUE::equals);
    return find(request.getId());
  }

  /** Manual assessment recorded: on the work list, application version 1. */
  ApplicationReadModel ensureReadyForManualAssessment(ApplicationCreateRequest request) {
    ApplicationReadModel current = ensureSubmitted(request);
    if (current.getAutoGranted() == AutoGrantedState.MANUAL) {
      return current;
    }
    recordAutoGrantOutcomeUseCase.recordReady(
        (MarkApplicationReadyCommand)
            autoGrantOutcomeCommandMapper.toCommand(
                request.getId(), new ManualOutcomeRequest(AutoGrantOutcome.MANUAL)));
    ApplicationReadModel ready =
        awaitApplication(request.getId(), app -> app.getAutoGranted() == AutoGrantedState.MANUAL);
    // The work-list row carries the assignment version later steps need.
    awaitWorkListItem(request.getId(), Objects::nonNull);
    return ready;
  }

  /** Ready for manual assessment and assigned to the dev-token caseworker. */
  ApplicationReadModel ensureAssignedToDevCaseworker(ApplicationCreateRequest request) {
    ApplicationReadModel current = ensureReadyForManualAssessment(request);
    if (PactIds.DEV_CASEWORKER.equals(current.getCaseworkerId())) {
      return current;
    }
    WorkListItemReadModel item = awaitWorkListItem(request.getId(), Objects::nonNull);
    assignWorkItemUseCase.execute(
        new AssignWorkItemCommand(
            request.getId(),
            PactIds.DEV_CASEWORKER,
            item.getAssignmentVersion(),
            "Assigned during Pact provider state setup",
            Instant.now()));
    return awaitApplication(
        request.getId(), app -> PactIds.DEV_CASEWORKER.equals(app.getCaseworkerId()));
  }

  /** Decided by the dev-token caseworker after manual assessment. GRANTED carries a certificate. */
  ApplicationReadModel ensureDecided(ApplicationCreateRequest request, DecisionStatus decision) {
    ApplicationReadModel current = ensureAssignedToDevCaseworker(request);
    if (current.getDecisionStatus() != null) {
      return current;
    }
    UUID proceedingId = current.getProceedings().getFirst().getId();
    makeApplicationDecisionUseCase.execute(
        makeDecisionCommandMapper.toCommand(
            request.getId(),
            PactIds.DEV_CASEWORKER,
            requestFactory.decision(proceedingId, decision)));
    return awaitApplication(request.getId(), app -> app.getDecisionStatus() != null);
  }

  /** Granted through the automatic path: no assignment, certificate recorded, data version 1. */
  ApplicationReadModel ensureAutoGranted(ApplicationCreateRequest request) {
    ApplicationReadModel current = ensureSubmitted(request);
    if (current.getAutoGranted() == AutoGrantedState.AUTOGRANTED) {
      return current;
    }
    recordAutoGrantOutcomeUseCase.record(
        autoGrantOutcomeCommandMapper.toCommand(
            request.getId(),
            new AutoGrantedOutcomeRequest(
                AutoGrantOutcome.AUTOGRANTED, Map.of("certificateNumber", "PACT-CERT-0001"))));
    return awaitApplication(
        request.getId(),
        app ->
            app.getAutoGranted() == AutoGrantedState.AUTOGRANTED && app.getCertificate() != null);
  }

  /** Submitted with one note. */
  void ensureNote(ApplicationCreateRequest request, String noteText) {
    ensureSubmitted(request);
    if (!notes(request.getId()).notes().isEmpty()) {
      return;
    }
    createNoteUseCase.execute(
        createNoteCommandMapper.toCommand(request.getId(), new CreateNoteRequest(noteText)));
    await()
        .atMost(PROJECTION_WAIT)
        .pollInterval(POLL_INTERVAL)
        .until(() -> notes(request.getId()), result -> !result.notes().isEmpty());
  }

  /** Both submitted and in one family group, with {@code lead} as the lead application. */
  void ensureLinked(ApplicationCreateRequest lead, ApplicationCreateRequest member) {
    ensureSubmitted(lead);
    ApplicationReadModel currentMember = ensureSubmitted(member);
    if (currentMember.getLinkedGroupId() != null) {
      return;
    }
    // Linking two standalone applications makes the target the lead of the new group.
    linkApplicationUseCase.execute(
        new LinkApplicationCommand(
            member.getId(), lead.getId(), LinkType.FAMILY, null, Instant.now(), PACT_CALLER));
    awaitApplication(member.getId(), app -> lead.getId().equals(app.getLeadApplicationId()));
    awaitApplication(lead.getId(), app -> app.getLinkedGroupId() != null);
  }

  /** Waits until the list projection returns the application in an unfiltered first page. */
  void awaitListed(UUID applicationId) {
    await()
        .atMost(PROJECTION_WAIT)
        .pollInterval(POLL_INTERVAL)
        .until(
            () ->
                queryGateway
                    .query(
                        new FindAllApplicationsQuery(
                            null, null, null, null, null, null, null, null, null, 1, 100),
                        FindAllApplicationsResult.class)
                    .join(),
            result ->
                result != null
                    && result.applications().stream()
                        .anyMatch(app -> applicationId.equals(app.getApplicationId())));
  }

  WorkListItemReadModel awaitWorkListItem(
      UUID itemId, java.util.function.Predicate<WorkListItemReadModel> condition) {
    return await()
        .atMost(PROJECTION_WAIT)
        .pollInterval(POLL_INTERVAL)
        .until(() -> workListItemReadRepository.findById(itemId).orElse(null), condition);
  }

  ApplicationReadModel awaitApplication(
      UUID applicationId, java.util.function.Predicate<ApplicationReadModel> condition) {
    return await()
        .atMost(PROJECTION_WAIT)
        .pollInterval(POLL_INTERVAL)
        .until(() -> find(applicationId), app -> app != null && condition.test(app));
  }

  ApplicationReadModel find(UUID applicationId) {
    return queryGateway
        .query(new FindApplicationByIdQuery(applicationId), ApplicationReadModel.class)
        .join();
  }

  private ApplicationNotesResult notes(UUID applicationId) {
    return queryGateway
        .query(
            new FindNotesForApplicationQuery(applicationId, new UnrestrictedReadAccessScope()),
            ApplicationNotesResult.class)
        .join();
  }
}
