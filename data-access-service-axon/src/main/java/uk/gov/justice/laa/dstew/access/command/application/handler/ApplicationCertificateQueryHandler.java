package uk.gov.justice.laa.dstew.access.command.application.handler;

import jakarta.annotation.Nullable;
import org.axonframework.messaging.queryhandling.annotation.QueryHandler;
import org.axonframework.modelling.annotation.InjectEntity;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ApplicationCertificateResult;
import uk.gov.justice.laa.dstew.access.command.application.certificate.FindApplicationCertificateQuery;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;

/** Answers certificate queries from the current Application aggregate. */
@Component
public class ApplicationCertificateQueryHandler {

  /** Returns null when the Application is missing, inaccessible, or its content is erased. */
  @QueryHandler
  public @Nullable ApplicationCertificateResult handle(
      FindApplicationCertificateQuery query,
      @InjectEntity(idProperty = "applicationId") @Nullable ApplicationAggregate application) {
    if (application == null || application.getApplicationId() == null) {
      return null;
    }
    var content = application.getState().content().orElse(null);
    if (content == null) {
      return null;
    }
    if (query.accessScope() instanceof OfficeCodeReadAccessScope officeScope) {
      String officeCode = content.provider() == null ? null : content.provider().getOfficeCode();
      if (officeCode == null || !officeScope.permittedOfficeCodes().contains(officeCode)) {
        return null;
      }
    }
    return new ApplicationCertificateResult(content.certificate());
  }
}
