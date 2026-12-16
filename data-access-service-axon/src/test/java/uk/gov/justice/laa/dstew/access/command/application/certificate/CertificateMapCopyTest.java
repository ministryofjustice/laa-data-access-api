package uk.gov.justice.laa.dstew.access.command.application.certificate;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreationDetails;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;

class CertificateMapCopyTest {

  @Test
  void givenJsonObject_whenRecorded_thenEachCertificateHolderKeepsAnImmutableSnapshot() {
    final UUID applicationId = UUID.randomUUID();
    Map<String, Object> nested = new LinkedHashMap<>();
    nested.put("count", 3);
    nested.put("empty", null);
    Map<String, Object> submitted = new LinkedHashMap<>();
    submitted.put("enabled", true);
    submitted.put("nested", nested);
    submitted.put("empty", null);
    Map<String, Object> expected = new LinkedHashMap<>(submitted);

    var event =
        new ApplicationCertificateUpdatedEvent(
            applicationId, 1L, Instant.parse("2026-07-22T10:00:00Z"), submitted);
    var command = new ReplaceApplicationCertificateCommand(applicationId, submitted);
    final var payload =
        ApplicationDataPayload.from(applicationCreationDetails(applicationId))
            .withCertificate(submitted);

    submitted.put("later", "change");

    assertImmutableSnapshot(Objects.requireNonNull(event.certificate()), expected);
    assertImmutableSnapshot(command.certificate(), expected);
    assertImmutableSnapshot(Objects.requireNonNull(payload.certificate()), expected);
  }

  private static void assertImmutableSnapshot(
      Map<String, Object> snapshot, Map<String, Object> expected) {
    assertThat(snapshot).containsExactlyEntriesOf(expected);
    assertThatThrownBy(() -> snapshot.put("later", "change"))
        .isInstanceOf(UnsupportedOperationException.class);
  }
}
