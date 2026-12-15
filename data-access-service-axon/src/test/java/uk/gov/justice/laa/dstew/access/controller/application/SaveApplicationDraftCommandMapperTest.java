package uk.gov.justice.laa.dstew.access.controller.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.testutils.AuthenticatedCallerFixture;
import uk.gov.justice.laa.dstew.access.util.PayloadFingerprint;

class SaveApplicationDraftCommandMapperTest {

  private final SaveApplicationDraftCommandMapper mapper =
      new SaveApplicationDraftCommandMapper(JsonMapper.builder().build());
  private final AuthenticatedCaller caller = AuthenticatedCallerFixture.providerForOffice("1A001B");

  @Test
  void givenValidRequest_whenCreateMapped_thenMapsAllFields() {
    UUID applicationId = UUID.randomUUID();
    CreateApplicationDraftRequest request =
        CreateApplicationDraftRequest.builder()
            .id(applicationId)
            .status(ApplicationStatus.APPLICATION_SUBMITTED)
            .laaReference("LAA-123")
            .applicationContent(Map.of("key", "value"))
            .build();

    CreateApplicationDraftCommand command = mapper.toCreateCommand(request, 1, caller);

    assertThat(command.applicationId()).isEqualTo(applicationId);
    assertThat(command.status()).isEqualTo("APPLICATION_SUBMITTED");
    assertThat(command.laaReference()).isEqualTo("LAA-123");
    assertThat(command.applicationContent()).containsEntry("key", "value");
    assertThat(command.schemaVersion()).isEqualTo(1);
    assertThat(command.occurredAt()).isNotNull();
    assertThat(command.caller()).isEqualTo(caller);
  }

  @Test
  void givenNullStatus_whenCreateMapped_thenStatusIsNull() {
    CreateApplicationDraftRequest request =
        CreateApplicationDraftRequest.builder()
            .id(UUID.randomUUID())
            .applicationContent(Map.of())
            .build();

    CreateApplicationDraftCommand command = mapper.toCreateCommand(request, 1, caller);

    assertThat(command.status()).isNull();
  }

  @Test
  void givenRequest_whenCreateMapped_thenFingerprintsSerialisedRequest() {
    CreateApplicationDraftRequest request =
        CreateApplicationDraftRequest.builder()
            .id(UUID.randomUUID())
            .laaReference("LAA-123")
            .applicationContent(Map.of())
            .build();

    CreateApplicationDraftCommand command = mapper.toCreateCommand(request, 1, caller);

    assertThat(command.requestFingerprint())
        .isEqualTo(
            PayloadFingerprint.compute(JsonMapper.builder().build().writeValueAsString(request)));
  }

  @Test
  void givenSerialisationFailure_whenCreateMapped_thenWrapsInIllegalStateException() {
    ObjectMapper objectMapper = mock(ObjectMapper.class);
    CreateApplicationDraftRequest request =
        CreateApplicationDraftRequest.builder().id(UUID.randomUUID()).build();
    SaveApplicationDraftCommandMapper failingMapper =
        new SaveApplicationDraftCommandMapper(objectMapper);

    when(objectMapper.writeValueAsString(request)).thenThrow(new JacksonException("boom") {});

    assertThatThrownBy(() -> failingMapper.toCreateCommand(request, 1, caller))
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("Unable to serialise CreateApplicationDraftRequest")
        .hasCauseInstanceOf(JacksonException.class);
  }
}
