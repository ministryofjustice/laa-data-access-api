package uk.gov.justice.laa.dstew.access.command.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationProvider;
import uk.gov.justice.laa.dstew.access.applicationcontent.ParsedAppContentDetails;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ApplicationCertificateUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.certificate.FindApplicationCertificateQuery;
import uk.gov.justice.laa.dstew.access.command.application.handler.ApplicationCertificateQueryHandler;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;

class ApplicationCertificateQueryHandlerTest {

  private static final UUID ID = UUID.randomUUID();
  private static final Map<String, Object> CERTIFICATE = Map.of("number", "certificate");
  private final ApplicationCertificateQueryHandler handler =
      new ApplicationCertificateQueryHandler();
  private final FindApplicationCertificateQuery query =
      new FindApplicationCertificateQuery(ID, new OfficeCodeReadAccessScope(Set.of("1A001B")));

  @Test
  void givenMissingOrUninitialisedApplication_whenReadingCertificate_thenReturnsNoResult() {
    assertThat(handler.handle(query, null)).isNull();
    assertThat(handler.handle(query, new ApplicationAggregate())).isNull();
  }

  @Test
  void givenErasedApplicationContent_whenReadingCertificate_thenReturnsNoResult() {
    ApplicationAggregate application = applicationWithContent(null);
    application.on(new ApplicationCertificateUpdatedEvent(ID, 2, Instant.EPOCH, null));

    assertThat(handler.handle(query, application)).isNull();
  }

  @Test
  void givenMissingProviderOrOfficeCode_whenReadingCertificate_thenAccessIsDenied() {
    var noProvider = applicationWithContent(ParsedAppContentDetails.builder().build());
    var noOffice =
        applicationWithContent(
            ParsedAppContentDetails.builder().provider(new ApplicationProvider()).build());
    noProvider.on(new ApplicationCertificateUpdatedEvent(ID, 2, Instant.EPOCH, CERTIFICATE));
    noOffice.on(new ApplicationCertificateUpdatedEvent(ID, 2, Instant.EPOCH, CERTIFICATE));

    assertThat(handler.handle(query, noProvider)).isNull();
    assertThat(handler.handle(query, noOffice)).isNull();
  }

  private static ApplicationAggregate applicationWithContent(ParsedAppContentDetails content) {
    var application = new ApplicationAggregate();
    application.on(
        new ApplicationCreatedEvent(
            ID,
            1,
            "fingerprint",
            "DRAFT",
            1,
            Instant.EPOCH,
            null,
            "1A001B",
            "reference",
            List.of(),
            content));
    return application;
  }
}
