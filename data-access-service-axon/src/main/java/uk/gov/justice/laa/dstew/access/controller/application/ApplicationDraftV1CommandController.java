package uk.gov.justice.laa.dstew.access.controller.application;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import uk.gov.justice.laa.dstew.access.api.ApplicationDraftsV1Api;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftSaveResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftV1UseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftV1UseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftV1Request;
import uk.gov.justice.laa.dstew.access.model.SaveApplicationDraftV1Response;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.model.SubmitApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.model.SubmitApplicationDraftV1Request;
import uk.gov.justice.laa.dstew.access.model.UpdateApplicationDraftV1Request;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodArguments;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodResponse;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;

/** HTTP command adapter for v1 Application draft writes. */
@RestController
public class ApplicationDraftV1CommandController implements ApplicationDraftsV1Api {

  private final CreateApplicationDraftV1UseCase createUseCase;
  private final UpdateApplicationDraftUseCase updateUseCase;
  private final SubmitApplicationDraftV1UseCase submitUseCase;
  private final ApplicationDraftV1CommandMapper mapper;
  private final AuthenticatedCallerFactory authenticatedCallerFactory;

  /** Creates the v1 command adapter. */
  public ApplicationDraftV1CommandController(
      CreateApplicationDraftV1UseCase createUseCase,
      UpdateApplicationDraftUseCase updateUseCase,
      SubmitApplicationDraftV1UseCase submitUseCase,
      ApplicationDraftV1CommandMapper mapper,
      AuthenticatedCallerFactory authenticatedCallerFactory) {
    this.createUseCase = createUseCase;
    this.updateUseCase = updateUseCase;
    this.submitUseCase = submitUseCase;
    this.mapper = mapper;
    this.authenticatedCallerFactory = authenticatedCallerFactory;
  }

  /** Creates a v1 Application draft and returns 201 once it is readable, otherwise 202. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<SaveApplicationDraftV1Response> saveApplicationDraftV1(
      ServiceName serviceName,
      CreateApplicationDraftV1Request createApplicationDraftV1Request,
      Integer schemaVersion) {
    CreateApplicationDraftV1Command command =
        mapper.toCreateCommand(
            createApplicationDraftV1Request,
            schemaVersion,
            authenticatedCallerFactory.currentCaller());
    URI location =
        ServletUriComponentsBuilder.fromCurrentContextPath()
            .path("/api/v0/applications/{applicationId}")
            .buildAndExpand(command.applicationId())
            .toUri();
    ApplicationDraftSaveResult result = createUseCase.execute(command);
    SaveApplicationDraftV1Response response =
        new SaveApplicationDraftV1Response(
            command.applicationId(), OffsetDateTime.now(ZoneOffset.UTC), result.draftVersion());
    return result.projected()
        ? ResponseEntity.created(location).body(response)
        : ResponseEntity.accepted().location(location).body(response);
  }

  /** Replaces the body of a v1 Application draft and returns the new draft version. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<SaveApplicationDraftV1Response> updateApplicationDraftV1(
      ServiceName serviceName,
      UUID applicationId,
      UpdateApplicationDraftV1Request updateApplicationDraftV1Request) {
    UpdateApplicationDraftCommand command =
        mapper.toUpdateCommand(
            applicationId,
            updateApplicationDraftV1Request,
            authenticatedCallerFactory.currentCaller());
    long draftVersion = updateUseCase.execute(command);
    return ResponseEntity.ok(
        new SaveApplicationDraftV1Response(
            applicationId, OffsetDateTime.now(ZoneOffset.UTC), draftVersion));
  }

  /** Submits a v1 Application draft, returning 200 once the Application is readable, else 202. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<SubmitApplicationDraftResponse> submitApplicationDraftV1(
      ServiceName serviceName, UUID applicationId, SubmitApplicationDraftV1Request request) {
    SubmitApplicationDraftV1Command command =
        mapper.toSubmitCommand(
            applicationId,
            request == null ? null : request.getDraftVersion(),
            authenticatedCallerFactory.currentCaller());
    URI location =
        ServletUriComponentsBuilder.fromCurrentContextPath()
            .path("/api/v0/applications/{id}")
            .buildAndExpand(applicationId)
            .toUri();
    SubmitApplicationDraftResponse response =
        new SubmitApplicationDraftResponse(applicationId, OffsetDateTime.now(ZoneOffset.UTC));
    boolean projected = submitUseCase.submit(command);
    return projected
        ? ResponseEntity.ok().location(location).body(response)
        : ResponseEntity.accepted().location(location).body(response);
  }
}
