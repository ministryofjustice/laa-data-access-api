package uk.gov.justice.laa.dstew.access.controller.application;

import java.net.URI;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.support.ServletUriComponentsBuilder;
import uk.gov.justice.laa.dstew.access.api.ApplicationDraftsApi;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest;
import uk.gov.justice.laa.dstew.access.model.SaveApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.model.SubmitApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodArguments;
import uk.gov.justice.laa.dstew.access.observability.logging.aspects.LogMethodResponse;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;

/** HTTP command adapter for Application draft writes. */
@RestController
public class ApplicationDraftCommandController implements ApplicationDraftsApi {

  private final CreateApplicationDraftUseCase createUseCase;
  private final SubmitApplicationDraftUseCase submitUseCase;
  private final SaveApplicationDraftCommandMapper saveCommandMapper;
  private final SubmitApplicationDraftCommandMapper submitCommandMapper;
  private final AuthenticatedCallerFactory callerFactory;

  /** Creates the command adapter. */
  public ApplicationDraftCommandController(
      CreateApplicationDraftUseCase createUseCase,
      SubmitApplicationDraftUseCase submitUseCase,
      SaveApplicationDraftCommandMapper saveCommandMapper,
      SubmitApplicationDraftCommandMapper submitCommandMapper,
      AuthenticatedCallerFactory callerFactory) {
    this.createUseCase = createUseCase;
    this.submitUseCase = submitUseCase;
    this.saveCommandMapper = saveCommandMapper;
    this.submitCommandMapper = submitCommandMapper;
    this.callerFactory = callerFactory;
  }

  /** Creates a new Application draft. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<SaveApplicationDraftResponse> saveApplicationDraft(
      ServiceName serviceName,
      CreateApplicationDraftRequest createApplicationDraftRequest,
      Integer schemaVersion) {
    CreateApplicationDraftCommand command =
        saveCommandMapper.toCreateCommand(
            createApplicationDraftRequest, schemaVersion, callerFactory.currentCaller());
    URI location =
        ServletUriComponentsBuilder.fromCurrentContextPath()
            .path("/api/v0/application-drafts/{applicationId}")
            .buildAndExpand(command.applicationId())
            .toUri();
    SaveApplicationDraftResponse response =
        new SaveApplicationDraftResponse(
            command.applicationId(), OffsetDateTime.now(ZoneOffset.UTC));
    createUseCase.execute(command);
    return ResponseEntity.created(location).body(response);
  }

  /** Submits an in-progress Application draft, promoting it to a fully created Application. */
  @Override
  @LogMethodArguments
  @LogMethodResponse
  public ResponseEntity<SubmitApplicationDraftResponse> submitApplicationDraft(
      ServiceName serviceName, UUID applicationId) {
    SubmitApplicationDraftCommand command =
        submitCommandMapper.toSubmitCommand(applicationId, callerFactory.currentCaller());
    URI location =
        ServletUriComponentsBuilder.fromCurrentContextPath()
            .path("/api/v0/applications/{id}")
            .buildAndExpand(applicationId)
            .toUri();
    SubmitApplicationDraftResponse response =
        new SubmitApplicationDraftResponse(applicationId, OffsetDateTime.now(ZoneOffset.UTC));
    submitUseCase.submit(command);
    return ResponseEntity.ok().location(location).body(response);
  }
}
