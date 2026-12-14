package uk.gov.justice.laa.dstew.access.testutils;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import uk.gov.justice.laa.dstew.access.command.application.decision.MakeApplicationDecisionUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.ready.MarkApplicationReadyCommand;
import uk.gov.justice.laa.dstew.access.command.application.ready.RecordAutoGrantOutcomeUseCase;
import uk.gov.justice.laa.dstew.access.controller.application.AutoGrantOutcomeCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.MakeDecisionCommandMapper;
import uk.gov.justice.laa.dstew.access.controller.application.SaveApplicationDraftCommandMapper;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.ManualOutcomeRequest;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationSubmissionProjectedQuery;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationByIdQuery;

/** Creates valid application examples in explicit lifecycle states for integration tests. */
public class ApplicationTestDataSeeder {
  private final QueryGateway queryGateway;
  private final CreateApplicationDraftUseCase createDraftUseCase;
  private final SubmitApplicationDraftUseCase submitDraftUseCase;
  private final MakeApplicationDecisionUseCase makeApplicationDecisionUseCase;
  private final RecordAutoGrantOutcomeUseCase recordAutoGrantOutcomeUseCase;
  private final SaveApplicationDraftCommandMapper saveDraftCommandMapper;
  private final MakeDecisionCommandMapper makeDecisionCommandMapper;
  private final AutoGrantOutcomeCommandMapper autoGrantOutcomeCommandMapper;

  public ApplicationTestDataSeeder(
      QueryGateway queryGateway,
      CreateApplicationDraftUseCase createDraftUseCase,
      SubmitApplicationDraftUseCase submitDraftUseCase,
      MakeApplicationDecisionUseCase makeApplicationDecisionUseCase,
      RecordAutoGrantOutcomeUseCase recordAutoGrantOutcomeUseCase,
      SaveApplicationDraftCommandMapper saveDraftCommandMapper,
      MakeDecisionCommandMapper makeDecisionCommandMapper,
      AutoGrantOutcomeCommandMapper autoGrantOutcomeCommandMapper) {
    this.queryGateway = queryGateway;
    this.createDraftUseCase = createDraftUseCase;
    this.submitDraftUseCase = submitDraftUseCase;
    this.makeApplicationDecisionUseCase = makeApplicationDecisionUseCase;
    this.recordAutoGrantOutcomeUseCase = recordAutoGrantOutcomeUseCase;
    this.saveDraftCommandMapper = saveDraftCommandMapper;
    this.makeDecisionCommandMapper = makeDecisionCommandMapper;
    this.autoGrantOutcomeCommandMapper = autoGrantOutcomeCommandMapper;
  }

  public void seed(
      UUID applicationId, ApplicationCreateRequest request, ApplicationLifecycle lifecycle) {
    seed(applicationId, request, lifecycle, null);
  }

  public void seed(
      UUID applicationId,
      ApplicationCreateRequest request,
      ApplicationLifecycle lifecycle,
      UUID caseworkerId) {
    SubmittedApplicationFixture.create(
        createDraftUseCase, submitDraftUseCase, saveDraftCommandMapper, request);
    awaitSubmissionProjected(applicationId);
    if (lifecycle.autoGranted()) {
      recordAutoGrantOutcomeUseCase.record(
          autoGrantOutcomeCommandMapper.toCommand(
              applicationId, new GeneratedRequestFactory("").autoGrant()));
      return;
    }
    if (lifecycle.makeDecision()) {
      UUID proceedingId =
          queryGateway
              .query(new FindApplicationByIdQuery(applicationId), ApplicationReadModel.class)
              .join()
              .getProceedings()
              .getFirst()
              .getId();
      recordAutoGrantOutcomeUseCase.recordReady(
          (MarkApplicationReadyCommand)
              autoGrantOutcomeCommandMapper.toCommand(
                  applicationId, new ManualOutcomeRequest(AutoGrantOutcome.MANUAL)));
      makeApplicationDecisionUseCase.execute(
          makeDecisionCommandMapper.toCommand(
              applicationId,
              caseworkerId == null ? UUID.randomUUID() : caseworkerId,
              new GeneratedRequestFactory("").decision(proceedingId, lifecycle.decisionStatus())));
    }
  }

  // Seeded applications are also read through list projections, so wait for them here.
  private void awaitSubmissionProjected(UUID applicationId) {
    Instant deadline = Instant.now().plus(Duration.ofSeconds(10));
    while (!Boolean.TRUE.equals(
        queryGateway
            .query(new ApplicationSubmissionProjectedQuery(applicationId), Boolean.class)
            .join())) {
      if (Instant.now().isAfter(deadline)) {
        throw new IllegalStateException("Create projection did not become available");
      }
      try {
        Thread.sleep(25);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
        throw new IllegalStateException(e);
      }
    }
  }
}
