package uk.gov.justice.laa.dstew.access.usecase.application;

import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_PROVIDER;

import java.util.UUID;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import uk.gov.justice.laa.dstew.access.command.application.draft.DraftDocumentResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindDraftDocumentQuery;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadAccessPolicyProvider;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationDocumentQuery;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.EvidenceDocumentDownload;
import uk.gov.justice.laa.dstew.access.security.EffectiveAuthorizationProvider;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;

/** Retrieves streamable content and metadata for a document owned by an Application. */
@Service
public class DownloadApplicationDocumentUseCase {

  private final QueryGateway queryGateway;
  private final SdsService sdsService;
  private final EffectiveAuthorizationProvider authorization;
  private final ApplicationReadAccessPolicyProvider readAccessPolicyProvider;

  /** Creates the use case with query, SDS and access policy dependencies. */
  public DownloadApplicationDocumentUseCase(
      QueryGateway queryGateway,
      SdsService sdsService,
      @Qualifier("entra") EffectiveAuthorizationProvider authorization,
      ApplicationReadAccessPolicyProvider readAccessPolicyProvider) {
    this.queryGateway = queryGateway;
    this.sdsService = sdsService;
    this.authorization = authorization;
    this.readAccessPolicyProvider = readAccessPolicyProvider;
  }

  /** Retrieves document metadata and content when the document belongs to the Application. */
  public EvidenceDocumentDownload downloadDocument(UUID applicationId, UUID documentId) {
    DraftDocumentResult draft =
        queryGateway
            .query(new FindDraftDocumentQuery(applicationId, documentId), DraftDocumentResult.class)
            .join();
    EvidenceDocument document;
    if (draft.openDraft()) {
      String officeCode = draft.officeCode();
      if (!SecurityHelper.getScopes().contains(ACCESS_AS_PROVIDER)
          || officeCode == null
          || officeCode.isBlank()
          || !readAccessPolicyProvider.resolve().permitsOfficeCode(officeCode.trim())) {
        throw new ResourceNotFoundException(
            "No document found with ID: %s for application: %s"
                .formatted(documentId, applicationId));
      }
      document = draft.document();
    } else {
      if (!authorization.hasAppRole("LAA_CASEWORKER") || !authorization.hasName()) {
        throw new AccessDeniedException("Access Denied");
      }
      document =
          queryGateway
              .query(
                  new FindApplicationDocumentQuery(applicationId, documentId),
                  EvidenceDocument.class)
              .join();
    }
    if (document == null) {
      throw new ResourceNotFoundException(
          "No document found with ID: %s for application: %s".formatted(documentId, applicationId));
    }
    return new EvidenceDocumentDownload(
        document,
        sdsService.getEvidenceFile(applicationId, documentId, document.storageFilename()));
  }
}
