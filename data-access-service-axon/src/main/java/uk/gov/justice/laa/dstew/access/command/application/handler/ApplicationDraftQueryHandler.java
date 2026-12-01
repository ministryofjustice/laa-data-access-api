package uk.gov.justice.laa.dstew.access.command.application.handler;

import jakarta.annotation.Nullable;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.FindApplicationDraftQuery;

/** Answers draft questions by loading the Application aggregate. */
@Component
public class ApplicationDraftQueryHandler {

  /** Loads content directly from the events so a projection cannot resurrect erased data. */
  @QueryHandler
  public ApplicationDraftResult handle(
      FindApplicationDraftQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    return ApplicationCommandHandlerSupport.findDraft(application)
        .map(
            draft ->
                new ApplicationDraftResult(
                    query.applicationId(),
                    draft.applicationContent(),
                    application.getState().getDraftMetadata(),
                    application.getState().getDraftVersion()))
        .orElse(ApplicationDraftResult.NONE);
  }

  /** Returns whether the Application has an open draft. */
  @QueryHandler
  public boolean handle(
      ApplicationDraftExistsQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    return ApplicationCommandHandlerSupport.findDraft(application).isPresent();
  }
}
