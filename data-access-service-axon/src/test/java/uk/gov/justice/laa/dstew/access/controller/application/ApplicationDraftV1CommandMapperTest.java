package uk.gov.justice.laa.dstew.access.controller.application;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftResult;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftV1Request;
import uk.gov.justice.laa.dstew.access.model.UpdateApplicationDraftV1Request;

class ApplicationDraftV1CommandMapperTest {

  private final ObjectMapper objectMapper = JsonMapper.builder().build();
  private final ApplicationDraftV1CommandMapper mapper =
      new ApplicationDraftV1CommandMapper(objectMapper);

  @Test
  void givenCreateRequestWithMetadata_whenMappingToCommand_thenMetadataIsRetainedAndExcludedFromSerialisedRequest() {
    UUID applicationId = UUID.randomUUID();
    var request =
        new CreateApplicationDraftV1Request()
            .id(applicationId)
            .laaReference("2-123456")
            .applicationContent(Map.of("incomplete", true))
            .metadata(Map.of("currentStep", "client"));

    CreateApplicationDraftV1Command command = mapper.toCreateCommand(request, 2);

    assertThat(command.metadata()).containsEntry("currentStep", "client");
    assertThat(command.schemaVersion()).isEqualTo(2);
    JsonNode business = readJson(command.serialisedRequest());
    assertThat(business.has("metadata")).isFalse();
    assertThat(business.has("status")).isFalse();
    assertThat(business.get("laaReference").asText()).isEqualTo("2-123456");
  }

  @Test
  void givenUpdateRequestWithMetadata_whenMappingToCommand_thenMetadataIsRetainedAndExcludedFromSerialisedRequest() {
    UUID applicationId = UUID.randomUUID();
    var request =
        new UpdateApplicationDraftV1Request()
            .laaReference("2-123456")
            .applicationContent(Map.of("incomplete", true))
            .metadata(Map.of("currentStep", "proceedings"));

    UpdateApplicationDraftCommand command = mapper.toUpdateCommand(applicationId, request, null);

    assertThat(command.applicationId()).isEqualTo(applicationId);
    assertThat(command.metadata()).containsEntry("currentStep", "proceedings");
    assertThat(readJson(command.serialisedRequest()).has("metadata")).isFalse();
    assertThat(readJson(command.serialisedRequest()).has("status")).isFalse();
  }

  @Test
  void givenUpdateRequest_whenMappingToCommand_thenSerialisedRequestOmitsTopLevelStatus() {
    var request =
        new UpdateApplicationDraftV1Request()
            .laaReference("2-123456")
            .applicationContent(Map.of("incomplete", true));

    UpdateApplicationDraftCommand command =
        mapper.toUpdateCommand(UUID.randomUUID(), request, null);

    assertThat(readJson(command.serialisedRequest()).has("status")).isFalse();
  }

  @Test
  void givenCreateRequest_whenMappingToCommand_thenSerialisedRequestOmitsTopLevelStatus() {
    var request =
        new CreateApplicationDraftV1Request()
            .id(UUID.randomUUID())
            .laaReference("2-123456")
            .applicationContent(Map.of("incomplete", true));

    CreateApplicationDraftV1Command command = mapper.toCreateCommand(request, 2);

    assertThat(readJson(command.serialisedRequest()).has("status")).isFalse();
  }

  @Test
  void givenDraftCommandsAndResult_whenConvertingToString_thenSensitiveContentAndMetadataAreExcluded() {
    UUID id = UUID.randomUUID();
    Map<String, Object> content = Map.of("name", "private-content");
    Map<String, Object> metadata = Map.of("note", "private-metadata");
    var create =
        new CreateApplicationDraftV1Command(
            id,
            "reference",
            content,
            "private-request",
            1,
            Instant.EPOCH,
            List.of(),
            metadata);
    var update =
        new UpdateApplicationDraftCommand(
            id,
            "reference",
            content,
            "private-request",
            Instant.EPOCH,
            List.of(),
            metadata,
            2L,
            null);
    var result = new ApplicationDraftResult(id, content, metadata, 2L);

    assertThat(create.toString()).contains(id.toString()).doesNotContain("private", "reference");
    assertThat(update.toString()).contains(id.toString()).doesNotContain("private", "reference");
    assertThat(result.toString())
        .contains(id.toString(), "draftVersion=2")
        .doesNotContain("private");
  }

  private JsonNode readJson(String json) {
    return objectMapper.readTree(json);
  }
}
