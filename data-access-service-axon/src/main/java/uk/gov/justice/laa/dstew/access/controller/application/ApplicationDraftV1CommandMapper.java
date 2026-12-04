package uk.gov.justice.laa.dstew.access.controller.application;

import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftV1Request;
import uk.gov.justice.laa.dstew.access.model.UpdateApplicationDraftV1Request;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Maps the generated v1 draft HTTP models to Axon commands. */
@Component
public class ApplicationDraftV1CommandMapper {

  private static final String METADATA_FIELD = "metadata";

  private final ObjectMapper objectMapper;

  public ApplicationDraftV1CommandMapper(ObjectMapper objectMapper) {
    this.objectMapper = objectMapper;
  }

  /** Creates a command for a new v1 draft using a service-generated Application ID. */
  public CreateApplicationDraftV1Command toCreateCommand(
      CreateApplicationDraftV1Request request, int schemaVersion, AuthenticatedCaller caller) {
    return new CreateApplicationDraftV1Command(
        UUID.randomUUID(),
        request.getOfficeCode(),
        request.getStatus() == null ? null : request.getStatus().name(),
        request.getLaaReference(),
        request.getApplicationContent(),
        serialiseBusinessRequest(request),
        schemaVersion,
        Instant.now(),
        request.getPotentialDuplicates(),
        request.getMetadata(),
        caller);
  }

  /** Creates a command replacing the body of the v1 draft for the given Application ID. */
  public UpdateApplicationDraftCommand toUpdateCommand(
      UUID applicationId, UpdateApplicationDraftV1Request request, AuthenticatedCaller caller) {
    return new UpdateApplicationDraftCommand(
        applicationId,
        request.getStatus() == null ? null : request.getStatus().name(),
        request.getLaaReference(),
        request.getApplicationContent(),
        serialiseBusinessRequest(request),
        Instant.now(),
        request.getPotentialDuplicates(),
        request.getMetadata(),
        request.getDraftVersion(),
        caller);
  }

  /** Creates a submit command for the given v1 draft. */
  public SubmitApplicationDraftV1Command toSubmitCommand(
      UUID applicationId, Long draftVersion, AuthenticatedCaller caller) {
    return new SubmitApplicationDraftV1Command(applicationId, Instant.now(), draftVersion, caller);
  }

  private String serialiseBusinessRequest(Object request) {
    try {
      ObjectNode node = objectMapper.valueToTree(request);
      node.remove(METADATA_FIELD);
      node.remove("draftVersion");
      return objectMapper.writeValueAsString(node);
    } catch (JacksonException exception) {
      throw new IllegalStateException("Unable to serialise draft request", exception);
    }
  }
}
