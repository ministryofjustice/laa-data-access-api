package uk.gov.justice.laa.dstew.access.bdd.steps;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.cucumber.java.en.Then;
import io.cucumber.java.en.When;
import io.cucumber.java.en_scouse.Youseknowlikewhen;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import uk.gov.justice.laa.dstew.access.bdd.client.ApplicationApi;
import uk.gov.justice.laa.dstew.access.bdd.config.BddConfiguration;
import uk.gov.justice.laa.dstew.access.bdd.fixtures.ApplicationFixtureFactory;
import uk.gov.justice.laa.dstew.access.bdd.support.ApiResponse;
import uk.gov.justice.laa.dstew.access.bdd.support.ScenarioContext;

public final class ApplicationSteps {
  private static final String DOCUMENT_FILE_NAME = "smoke-application-evidence.pdf";
  private static final byte[] DOCUMENT_CONTENTS =
      "%PDF-1.4\nBDD application evidence\n%%EOF".getBytes(StandardCharsets.UTF_8);

  private final ApplicationApi applications;
  private final ApplicationFixtureFactory fixtures;
  private final BddConfiguration configuration;
  private final ScenarioContext context;

  public ApplicationSteps(
      ApplicationApi applications,
      ApplicationFixtureFactory fixtures,
      BddConfiguration configuration,
      ScenarioContext context) {
    this.applications = applications;
    this.fixtures = fixtures;
    this.configuration = configuration;
    this.context = context;
  }

  @Youseknowlikewhen("I create a valid application draft")
  public void createDraft() {
    context.applicationId(UUID.randomUUID());
    context.proceedingId(UUID.randomUUID());
    assertStatus(
        context,
        "I create a valid application draft",
        applications.createDraft(
            fixtures.draft(
                context.applicationId(),
                context.proceedingId(),
                configuration.providerOfficeCode())),
        201);
  }

  /** Creates an incomplete V1 draft and records its generated identifier and version. */
  @When("I create an incomplete V1 application draft")
  public void createIncompleteV1Draft() {
    ApiResponse response =
        applications.createDraftV1(
            Map.of(
                "officeCode", configuration.providerOfficeCode(),
                "applicationContent", Map.of("client", Map.of("firstName", "Ada")),
                "metadata", Map.of("formState", "incomplete")));
    assertStatus(context, "I create an incomplete V1 application draft", response, 201, 202);
    String applicationId = response.body().path("applicationId").asText(null);
    assertNotNull(applicationId, "The create response must contain the generated application ID");
    context.applicationId(UUID.fromString(applicationId));
    context.proceedingId(UUID.randomUUID());
    context.draftVersion(response.body().path("draftVersion").asLong());
  }

  /** Reads the open draft and checks its content, metadata, identifier and version. */
  @Then("the open draft is readable at version {int}")
  public void openDraftIsReadableAtVersion(int expectedVersion) {
    ApiResponse response = applications.get(context.applicationId());
    assertStatus(context, "the open draft is readable", response, 200);
    assertEquals(
        context.applicationId().toString(), response.body().path("applicationId").asText());
    assertEquals(expectedVersion, response.body().path("draftVersion").asInt());
    assertTrue(response.body().path("applicationContent").isObject());
    assertTrue(response.body().path("metadata").isObject());
    if (expectedVersion == 0) {
      assertEquals(
          "Ada",
          response.body().path("applicationContent").path("client").path("firstName").asText());
      assertEquals("incomplete", response.body().path("metadata").path("formState").asText());
    } else {
      assertEquals(
          configuration.providerOfficeCode(),
          response.body().path("applicationContent").path("provider").path("officeCode").asText());
      assertEquals("complete", response.body().path("metadata").path("formState").asText());
    }
    context.draftVersion(response.body().path("draftVersion").asLong());
  }

  /** Replaces the incomplete content with a complete body using the last-read version. */
  @When("I save complete content to the draft")
  public void saveCompleteContentToDraft() {
    Map<String, Object> request =
        new LinkedHashMap<>(
            fixtures.versionedDraft(
                context.applicationId(),
                context.proceedingId(),
                configuration.providerOfficeCode()));
    request.put("draftVersion", context.draftVersion());
    ApiResponse response = applications.updateDraftV1(context.applicationId(), request);
    assertStatus(context, "I save complete content to the draft", response, 200);
    context.draftVersion(response.body().path("draftVersion").asLong());
  }

  /** Submits the draft using its current version. */
  @When("I submit the draft at its current version")
  public void submitV1Draft() {
    assertStatus(
        context,
        "I submit the draft at its current version",
        applications.submitDraftV1(context.applicationId(), context.draftVersion()),
        200,
        202);
  }

  /** Confirms the submitted Application response does not contain draft metadata. */
  @Then("draft metadata is absent from the submitted application")
  public void draftMetadataIsAbsentFromSubmittedApplication() {
    assertNotNull(context.lastResponse(), "The submitted Application response must be available");
    assertFalse(context.lastResponse().body().has("metadata"));
  }

  @When("I upload a document to the application")
  public void uploadDocument() {
    ApiResponse response =
        applications.uploadDocument(context.applicationId(), DOCUMENT_FILE_NAME, DOCUMENT_CONTENTS);
    assertStatus(context, "I upload a document to the application", response, 201);
    assertEquals(DOCUMENT_FILE_NAME, response.body().path("fileName").asText());
    assertNotNull(response.body().path("documentId").asText(null));
  }

  @When("I submit the application draft")
  public void submitDraft() {
    assertStatus(
        context,
        "I submit the application draft",
        applications.submitDraft(context.applicationId()),
        200,
        202);
  }

  @Then("the application is eventually submitted")
  public void submitted() {
    ApiResponse response = applications.awaitSubmitted(context.applicationId());
    context.lastResponse(response);
    context.applicationVersion(response.body().path("version").asLong());
  }

  @When("the application auto-grant outcome is recorded as {string}")
  public void recordAutoGrantOutcome(String outcome) {
    assertStatus(
        context,
        "the application auto-grant outcome is recorded as \"" + outcome + "\"",
        applications.recordAutoGrantOutcome(context.applicationId(), outcome),
        200,
        204);
  }

  @Then("the application is eventually ready for manual assessment")
  public void readyForManualAssessment() {
    context.lastResponse(applications.awaitAutoGrantOutcome(context.applicationId(), "MANUAL"));
  }

  @When("I decide the application as {string}")
  public void decide(String decision) {
    ApiResponse latest = applications.get(context.applicationId());
    context.applicationVersion(latest.body().path("version").asLong());
    assertStatus(
        context,
        "I decide the application as \"" + decision + "\"",
        applications.decide(
            context.applicationId(),
            fixtures.decision(context.proceedingId(), context.applicationVersion(), decision)),
        204);
  }

  @Then("the application is eventually decided as {string}")
  public void decided(String decision) {
    context.lastResponse(applications.awaitDecision(context.applicationId(), decision));
  }

  private static void assertStatus(
      ScenarioContext context, String step, ApiResponse response, int... statuses) {
    context.lastResponse(response);
    if (!response.hasStatus(statuses))
      assertEquals(
          statuses[0],
          response.status(),
          "Step failed: " + step + ". Unexpected response: " + response.body());
  }
}
