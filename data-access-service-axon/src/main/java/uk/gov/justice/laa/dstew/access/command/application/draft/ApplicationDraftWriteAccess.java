package uk.gov.justice.laa.dstew.access.command.application.draft;

import java.util.UUID;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;
import uk.gov.justice.laa.dstew.access.security.DraftAccess;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;

/** Checks provider scope before lookup and office ownership before draft writes. */
@Component
public class ApplicationDraftWriteAccess {
  private final QueryGateway queryGateway;
  private final OfficeCodeWriteAccessPolicy officePolicy;
  private final AuthenticatedCallerFactory callerFactory;

  public ApplicationDraftWriteAccess(
      QueryGateway queryGateway,
      OfficeCodeWriteAccessPolicy officePolicy,
      AuthenticatedCallerFactory callerFactory) {
    this.queryGateway = queryGateway;
    this.officePolicy = officePolicy;
    this.callerFactory = callerFactory;
  }

  public void requireOffice(String officeCode) {
    DraftAccess.requireProvider();
    officePolicy.requireOfficeCodeWriteAccess(officeCode, callerFactory.currentCaller());
  }

  public void requireDraft(UUID applicationId) {
    DraftAccess.requireProvider();
    ApplicationDraftOffice draft =
        queryGateway
            .query(new ApplicationDraftOfficeQuery(applicationId), ApplicationDraftOffice.class)
            .join();
    if (draft == null) {
      throw new ResourceNotFoundException(
          "No application draft found with Application ID: " + applicationId);
    }
    requireOffice(draft.officeCode());
  }
}
