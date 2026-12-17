package uk.gov.justice.laa.dstew.access.command.application.priorauthority;

import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.ValidatePriorAuthorityGroupEligibilityCommand;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationGroupRouteResolver;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;

/** Validates application eligibility and dispatches a create-prior-authority-draft command. */
@Component
public class CreatePriorAuthorityDraftUseCase {

  private final RetryingCommandDispatcher dispatcher;
  private final ApplicationGroupRouteResolver routeResolver;

  public CreatePriorAuthorityDraftUseCase(
      RetryingCommandDispatcher dispatcher, ApplicationGroupRouteResolver routeResolver) {
    this.dispatcher = dispatcher;
    this.routeResolver = routeResolver;
  }

  /**
   * Validates the application is granted and dispatches the create-draft command. The draft is
   * readable from its aggregate as soon as the command commits.
   *
   * @throws RuntimeException propagated from validation if the application is not granted
   */
  @AllowApiCaseworker
  @Transactional
  public void execute(CreatePriorAuthorityDraftCommand command) {
    SecurityHelper.requireProviderScope(command.caller().delegatedScopes());
    dispatcher.dispatch(new ValidateApplicationGrantedCommand(command.applicationId()));
    routeResolver
        .resolveGroupForPriorAuthorityCreation(command.applicationId())
        .ifPresent(
            groupId ->
                dispatcher.dispatch(
                    new ValidatePriorAuthorityGroupEligibilityCommand(
                        groupId, command.applicationId())));
    dispatcher.dispatch(command);
  }
}
