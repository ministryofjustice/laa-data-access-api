package uk.gov.justice.laa.dstew.access.usecase.application.priorauthority;

import static uk.gov.justice.laa.dstew.access.security.SecurityHelper.ACCESS_AS_PROVIDER;

import java.util.Optional;
import java.util.UUID;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityResult;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityStatus;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadAccessPolicyProvider;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.FindPriorAuthorityByPriorAuthorityIdQuery;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.UnrestrictedReadAccessScope;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;

/** Retrieves a Prior Authority submission from its projection. */
@Service
public class GetPriorAuthorityUseCase {

  private final QueryGateway queryGateway;
  private final ApplicationReadAccessPolicyProvider accessPolicyProvider;

  /**
   * Constructor for GetPriorAuthorityUseCase.
   *
   * @param queryGateway The Axon QueryGateway used to query Prior Authority read models
   */
  public GetPriorAuthorityUseCase(
      QueryGateway queryGateway, ApplicationReadAccessPolicyProvider accessPolicyProvider) {
    this.queryGateway = queryGateway;
    this.accessPolicyProvider = accessPolicyProvider;
  }

  /** Retrieves the Prior Authority identified by its submission ID. */
  @AllowApiCaseworker
  public PriorAuthorityResult getPriorAuthority(UUID priorAuthorityId) {
    ReadAccessScope scope;
    AccessDeniedException denied = null;
    try {
      scope = accessPolicyProvider.resolve();
    } catch (AccessDeniedException ex) {
      denied = ex;
      scope = new UnrestrictedReadAccessScope();
    }
    PriorAuthorityResult priorAuthority =
        queryGateway
            .query(
                new FindPriorAuthorityByPriorAuthorityIdQuery(priorAuthorityId, scope),
                PriorAuthorityResult.class)
            .join();
    if (priorAuthority != null
        && PriorAuthorityStatus.DRAFT.name().equals(priorAuthority.status())
        && !SecurityHelper.getScopes().contains(ACCESS_AS_PROVIDER)) {
      priorAuthority = null;
    }
    if (priorAuthority != null && denied != null) {
      throw denied;
    }
    return Optional.ofNullable(priorAuthority)
        .orElseThrow(
            () ->
                new ResourceNotFoundException(
                    "No prior authority found with ID: " + priorAuthorityId));
  }
}
