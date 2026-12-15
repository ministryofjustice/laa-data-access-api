package uk.gov.justice.laa.dstew.access.command.application.handler;

import jakarta.annotation.Nullable;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftOffice;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftOfficeQuery;

/** Answers draft questions by loading the Application aggregate. */
@Component
public class ApplicationDraftQueryHandler {

  /** Returns the office code of the Application's draft, or null when absent. */
  @QueryHandler
  public @Nullable ApplicationDraftOffice handle(
      ApplicationDraftOfficeQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    return ApplicationCommandHandlerSupport.findDraft(application)
        .map(draft -> new ApplicationDraftOffice(application.getState().getOfficeCode()))
        .orElse(null);
  }

  /** Returns whether the Application has an open draft. */
  @QueryHandler
  public boolean handle(
      ApplicationDraftExistsQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    return ApplicationCommandHandlerSupport.findDraft(application).isPresent();
  }
}
