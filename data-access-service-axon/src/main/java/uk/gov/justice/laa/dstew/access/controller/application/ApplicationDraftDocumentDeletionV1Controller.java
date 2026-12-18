package uk.gov.justice.laa.dstew.access.controller.application;

import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.RestController;
import uk.gov.justice.laa.dstew.access.api.ApplicationDraftDocumentDeletionV1Api;
import uk.gov.justice.laa.dstew.access.command.application.draft.DeleteApplicationDraftDocumentV1UseCase;
import uk.gov.justice.laa.dstew.access.model.ServiceName;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;

/** HTTP adapter for v1 Application draft document deletion. */
@RestController
@RequiredArgsConstructor
public class ApplicationDraftDocumentDeletionV1Controller
    implements ApplicationDraftDocumentDeletionV1Api {
  private final DeleteApplicationDraftDocumentV1UseCase useCase;
  private final AuthenticatedCallerFactory authenticatedCallerFactory;

  @Override
  // Error media types in the generated API must not restrict a bodyless success.
  @DeleteMapping(PATH_DELETE_APPLICATION_DRAFT_DOCUMENT_V1)
  public ResponseEntity<Void> deleteApplicationDraftDocumentV1(
      ServiceName serviceName, UUID applicationId, UUID documentId) {
    useCase.execute(applicationId, documentId, authenticatedCallerFactory.currentCaller());
    return ResponseEntity.noContent().build();
  }
}
