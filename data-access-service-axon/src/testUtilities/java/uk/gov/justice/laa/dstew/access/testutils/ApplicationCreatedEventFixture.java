package uk.gov.justice.laa.dstew.access.testutils;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationProvider;
import uk.gov.justice.laa.dstew.access.applicationcontent.Proceeding;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetails;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDecider;
import uk.gov.justice.laa.dstew.access.util.PayloadFingerprint;

/** Builds compact Application events for aggregate and factory fixture tests. */
public final class ApplicationCreatedEventFixture {

  private ApplicationCreatedEventFixture() {}

  /** Creates a minimal event with stable values for the supplied identifier. */
  public static ApplicationCreatedEvent applicationCreatedEvent(UUID applicationId) {
    return applicationCreatedEvent(applicationId, applicationCreationDetails(applicationId));
  }

  /** Creates an event, carrying content and proceeding IDs, from the supplied details. */
  public static ApplicationCreatedEvent applicationCreatedEvent(
      UUID applicationId, ApplicationCreationDetails details) {
    return applicationCreatedEvent(applicationId, details, 0L);
  }

  /** Creates an event with the supplied current application version. */
  public static ApplicationCreatedEvent applicationCreatedEvent(
      UUID applicationId, long applicationVersion) {
    return applicationCreatedEvent(
        applicationId, applicationCreationDetails(applicationId), applicationVersion);
  }

  /** Creates an event with content and the supplied current application version. */
  public static ApplicationCreatedEvent applicationCreatedEvent(
      UUID applicationId, ApplicationCreationDetails details, long applicationVersion) {
    return ApplicationDecider.decideSubmitDraft(
        applicationId, 0L, PayloadFingerprint.compute("{}"), details, applicationVersion);
  }

  /** Creates minimal creation details with stable values for the supplied identifier. */
  public static ApplicationCreationDetails applicationCreationDetails(UUID applicationId) {
    return new ApplicationCreationDetails(
        "APPLICATION_SUBMITTED",
        "LAA-123",
        null,
        ApplicationProvider.builder().officeCode("1A001B").build(),
        List.of(),
        1,
        Instant.parse("2026-07-14T12:30:00Z"),
        false,
        "Family",
        "special children act (SCA)",
        "MAT",
        "KPBLW",
        List.of(
            Proceeding.builder()
                .id(UUID.nameUUIDFromBytes(("proceeding-" + applicationId).getBytes()))
                .leadProceeding(true)
                .code("SE003")
                .description("Care order")
                .categoryOfLaw("Family")
                .categoryOfLawCode("MAT")
                .matterType("special children act (SCA)")
                .matterTypeCode("KPBLW")
                .build()),
        Instant.parse("2026-07-15T08:00:00Z"),
        List.of());
  }
}
