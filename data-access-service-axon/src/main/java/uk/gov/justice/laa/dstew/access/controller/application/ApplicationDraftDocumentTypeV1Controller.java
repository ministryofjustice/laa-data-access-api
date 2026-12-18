package uk.gov.justice.laa.dstew.access.controller.application;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.justice.laa.dstew.access.api.ApplicationDraftDocumentTypeV1Api;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftDocumentTypeV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftDocumentTypeV1UseCase;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.model.UpdateApplicationDraftDocumentTypeV1Request;
import uk.gov.justice.laa.dstew.access.model.UpdateApplicationDraftDocumentTypeV1Response;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;

/** HTTP adapter for changing an Application draft document's classification. */
@RestController
@RequiredArgsConstructor
public class ApplicationDraftDocumentTypeV1Controller implements ApplicationDraftDocumentTypeV1Api {
  private final UpdateApplicationDraftDocumentTypeV1UseCase useCase;
  private final AuthenticatedCallerFactory authenticatedCallerFactory;

  @Override
  // The generated mapping also lists error media types, which are not valid success types.
  @PatchMapping(
      path = PATH_UPDATE_APPLICATION_DRAFT_DOCUMENT_TYPE_V1,
      consumes = MediaType.APPLICATION_JSON_VALUE,
      produces = MediaType.APPLICATION_JSON_VALUE)
  public ResponseEntity<UpdateApplicationDraftDocumentTypeV1Response>
      updateApplicationDraftDocumentTypeV1(
          ServiceName serviceName,
          UUID applicationId,
          UUID documentId,
          UpdateApplicationDraftDocumentTypeV1Request request) {
    var type = request.getDocumentType();
    useCase.execute(
        new UpdateApplicationDraftDocumentTypeV1Command(
            applicationId,
            documentId,
            type.getValue(),
            authenticatedCallerFactory.currentCaller()));
    return ResponseEntity.ok(new UpdateApplicationDraftDocumentTypeV1Response(documentId, type));
  }
}
