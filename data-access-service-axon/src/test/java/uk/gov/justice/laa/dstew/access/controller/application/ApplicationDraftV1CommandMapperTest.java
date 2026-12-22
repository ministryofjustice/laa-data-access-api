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
  void givenCreateWithoutContent_whenMapping_thenStartsWithEmptyContent() {
    var request = new CreateApplicationDraftV1Request().officeCode("1A001B");

    CreateApplicationDraftV1Command command = mapper.toCreateCommand(request, 1, null);

    assertThat(command.applicationContent()).isEmpty();
    assertThat(command.laaReference()).isNull();
    assertThat(command.potentialDuplicates()).isEmpty();
  }

  @Test
  void
      givenMinimalCreateRequestWithStash_whenMappingToCommand_thenOnlyOfficeCodeIsBusinessContent() {
    var request =
        new CreateApplicationDraftV1Request()
            .officeCode("1A001B")
            .stash(Map.of("currentStep", "client"));

    CreateApplicationDraftV1Command command = mapper.toCreateCommand(request, 2, null);

    assertThat(command.stash()).containsEntry("currentStep", "client");
    assertThat(command.schemaVersion()).isEqualTo(2);
    JsonNode business = readJson(command.serialisedRequest());
    assertThat(business.has("stash")).isFalse();
    assertThat(business.has("status")).isFalse();
    assertThat(business.get("officeCode").asText()).isEqualTo("1A001B");
    assertThat(business.has("applicationContent")).isFalse();
    assertThat(business.has("laaReference")).isFalse();
    assertThat(business.has("potentialDuplicates")).isFalse();
    assertThat(business.has("id")).isFalse();
  }

  @Test
  void
      givenUpdateRequestWithStash_whenMappingToCommand_thenStashIsRetainedAndExcludedFromSerialisedRequest() {
    UUID applicationId = UUID.randomUUID();
    var request =
        new UpdateApplicationDraftV1Request()
            .laaReference("2-123456")
            .applicationContent(Map.of("incomplete", true))
            .stash(Map.of("currentStep", "proceedings"));

    UpdateApplicationDraftCommand command = mapper.toUpdateCommand(applicationId, request, null);

    assertThat(command.applicationId()).isEqualTo(applicationId);
    assertThat(command.stash()).containsEntry("currentStep", "proceedings");
    assertThat(readJson(command.serialisedRequest()).has("stash")).isFalse();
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
    var request = new CreateApplicationDraftV1Request().officeCode("1A001B");

    CreateApplicationDraftV1Command command = mapper.toCreateCommand(request, 2, null);

    assertThat(readJson(command.serialisedRequest()).has("status")).isFalse();
  }

  @Test
  void
      givenDraftCommandsAndResult_whenConvertingToString_thenSensitiveContentAndStashAreExcluded() {
    UUID id = UUID.randomUUID();
    Map<String, Object> content = Map.of("name", "private-content");
    Map<String, Object> stash = Map.of("note", "private-stash");
    var create =
        new CreateApplicationDraftV1Command(
            id,
            "1A001B",
            "reference",
            content,
            "private-request",
            1,
            Instant.EPOCH,
            List.of(),
            stash,
            null);
    var update =
        new UpdateApplicationDraftCommand(
            id, "reference", content, "private-request", Instant.EPOCH, List.of(), stash, 2L, null);
    var result =
        new ApplicationDraftResult(
            id, content, stash, 2L, List.of(), Map.of(UUID.randomUUID(), "private-file.pdf"));

    assertThat(create.toString()).contains(id.toString()).doesNotContain("private", "reference");
    assertThat(update.toString()).contains(id.toString()).doesNotContain("private", "reference");
    assertThat(result.toString())
        .contains(id.toString(), "version=2")
        .doesNotContain("private", "private-file.pdf");
  }

  private JsonNode readJson(String json) {
    return objectMapper.readTree(json);
  }
}
