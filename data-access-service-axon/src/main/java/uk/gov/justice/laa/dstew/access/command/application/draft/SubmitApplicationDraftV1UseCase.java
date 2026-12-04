package uk.gov.justice.laa.dstew.access.command.application.draft;

import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.query.ProjectionReadinessGateway;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationSubmissionProjectedQuery;
import uk.gov.justice.laa.dstew.access.security.AllowApiCaseworker;
import uk.gov.justice.laa.dstew.access.security.ApplicationDraftAccess;

/**
 * Dispatches a v1 submit-draft command, waiting for the projection to confirm the Application is
 * readable.
 */
@Component
public class SubmitApplicationDraftV1UseCase {

  private final RetryingCommandDispatcher dispatcher;
  private final ProjectionReadinessGateway projectionGateway;

  public SubmitApplicationDraftV1UseCase(
      RetryingCommandDispatcher dispatcher, ProjectionReadinessGateway projectionGateway) {
    this.dispatcher = dispatcher;
    this.projectionGateway = projectionGateway;
  }

  /** Dispatches the submit command and reports whether the projection became readable. */
  @AllowApiCaseworker
  public boolean submit(SubmitApplicationDraftV1Command command) {
    ApplicationDraftAccess.requireAccess();
    return projectionGateway.awaitProjection(
        new ApplicationSubmissionProjectedQuery(command.applicationId()),
        () -> dispatcher.dispatch(command));
  }
}
