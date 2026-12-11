package uk.gov.justice.laa.dstew.dataaccesstools.cli.applications;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import picocli.CommandLine;
import uk.gov.justice.laa.dstew.dataaccesstools.cli.DataAccessToolsCommand;

class ApplicationsCommandTest {
  private static final ObjectMapper MAPPER = new ObjectMapper();
  // Picocli resolves ${LAA_OFFICE_CODE} from system properties before environment variables.
  private static final String OFFICE_CODE_VARIABLE = "LAA_OFFICE_CODE";
  private HttpServer server;
  private final List<Request> requests = new ArrayList<>();
  private final Map<UUID, JsonNode> drafts = new HashMap<>();
  private int failedDrafts;
  private int submissionStatus = 200;

  @BeforeEach
  void startServer() throws IOException {
    server = HttpServer.create(new InetSocketAddress(0), 0);
    server.createContext("/", this::respond);
    server.start();
  }

  @AfterEach
  void stopServer() {
    server.stop(0);
    System.clearProperty(OFFICE_CODE_VARIABLE);
  }

  @Test
  void createsCompleteDraftsWithoutSubmitting() {
    assertEquals(0, execute("create-draft", "--count", "2", "--office-code", "1A234B"));
    assertEquals(2, requests.size());
    requests.forEach(request -> assertEquals("/api/v0/application-drafts", request.path()));
    drafts.forEach(
        (applicationId, draft) -> {
          assertEquals(applicationId.toString(), draft.required("id").asText());
          assertEquals("APPLICATION_SUBMITTED", draft.required("status").asText());
          JsonNode content = draft.required("applicationContent");
          assertTrue(content.required("provider").has("officeCode"));
          assertEquals("1A234B", content.required("provider").required("officeCode").asText());
          assertTrue(content.required("client").required("addresses").size() > 0);
          assertTrue(content.required("proceedings").get(0).required("leadProceeding").asBoolean());
        });
  }

  @Test
  void rotatesThroughSuppliedOfficeCodes() throws IOException {
    assertEquals(0, execute("create-draft", "--count", "3", "--office-code", "1A234B,2B345C"));
    assertEquals(List.of("1A234B", "2B345C", "1A234B"), requestedOfficeCodes());
  }

  @Test
  void acceptsRepeatedOfficeCodeOptions() {
    assertEquals(
        0,
        execute(
            "create-draft", "--count", "2", "--office-code", "1A234B", "--office-code", "2B345C"));
    assertEquals(2, requests.size());
  }

  @Test
  void usesOfficeCodesFromVariableWhenOptionOmitted() throws IOException {
    System.setProperty(OFFICE_CODE_VARIABLE, "1A234B,2B345C");
    assertEquals(0, execute("create-draft", "--count", "2"));
    assertEquals(List.of("1A234B", "2B345C"), requestedOfficeCodes());
  }

  @Test
  void prefersOfficeCodeOptionOverVariable() throws IOException {
    System.setProperty(OFFICE_CODE_VARIABLE, "1A234B");
    assertEquals(0, execute("create", "--count", "1", "--office-code", "9Z999Z"));
    assertEquals(List.of("9Z999Z"), requestedOfficeCodes());
  }

  @Test
  void rejectsInvalidOfficeCodeFromVariable() {
    System.setProperty(OFFICE_CODE_VARIABLE, "invalid");
    assertEquals(2, execute("create-draft", "--count", "1"));
    assertTrue(requests.isEmpty());
  }

  @Test
  void createsOneOpponentByDefaultAndHonoursOpponentCount() {
    assertEquals(0, execute("create-draft", "--count", "1", "--office-code", "1A234B"));
    assertEquals(1, onlyDraftOpponents().size());

    drafts.clear();
    assertEquals(
        0,
        execute(
            "create-draft", "--count", "1", "--opponent-count", "3", "--office-code", "1A234B"));
    assertEquals(3, onlyDraftOpponents().size());
  }

  @Test
  void allowsZeroOpponents() {
    assertEquals(
        0,
        execute(
            "create-draft", "--count", "1", "--opponent-count", "0", "--office-code", "1A234B"));
    assertEquals(0, onlyDraftOpponents().size());
  }

  @ParameterizedTest
  @MethodSource("forcedOpponentTypes")
  void forcesOpponentTypeWithOnlyItsRequiredFields(
      String option, String expectedType, List<String> presentFields, List<String> absentFields) {
    assertEquals(
        0,
        execute(
            "create-draft",
            "--count",
            "1",
            "--opponent-count",
            "5",
            "--opponent-type",
            option,
            "--office-code",
            "1A234B"));
    JsonNode opponents = onlyDraftOpponents();
    assertEquals(5, opponents.size());
    opponents.forEach(
        opponent -> {
          assertEquals(expectedType, opponent.required("opponentType").asText());
          presentFields.forEach(field -> assertFalse(opponent.required(field).asText().isBlank()));
          absentFields.forEach(field -> assertFalse(opponent.has(field)));
        });
  }

  static Stream<Arguments> forcedOpponentTypes() {
    return Stream.of(
        Arguments.of(
            "organisation",
            "ORGANISATION",
            List.of("organisationName"),
            List.of("firstName", "lastName")),
        Arguments.of(
            "INDIVIDUAL",
            "INDIVIDUAL",
            List.of("firstName", "lastName"),
            List.of("organisationName")));
  }

  @Test
  void randomisesOpponentTypesByDefault() {
    assertEquals(
        0,
        execute(
            "create-draft", "--count", "1", "--opponent-count", "50", "--office-code", "1A234B"));
    var types = new HashSet<String>();
    onlyDraftOpponents().forEach(opponent -> types.add(opponent.required("opponentType").asText()));
    assertEquals(Set.of("INDIVIDUAL", "ORGANISATION"), types);
  }

  @Test
  void defaultCreateOnlyCreatesAndSubmits() {
    assertEquals(0, execute("create", "--count", "1", "--office-code", "1A234B"));
    assertEquals(2, requests.size());
    assertEquals("/api/v0/application-drafts", requests.getFirst().path());
    UUID applicationId = drafts.keySet().iterator().next();
    assertEquals(
        "/api/v0/application-drafts/" + applicationId + "/submit", requests.getLast().path());
    assertEquals("", requests.getLast().body());
  }

  @ParameterizedTest
  @EnumSource(ApplicationCreationWorkflow.Outcome.class)
  void acceptsAllLowercaseOutcomes(ApplicationCreationWorkflow.Outcome outcome) throws IOException {
    assertEquals(
        0,
        execute(
            "create",
            "--count",
            "1",
            "--outcome",
            outcome.name().toLowerCase(Locale.ROOT),
            "--office-code",
            "1A234B"));
    List<String> methods = requests.stream().map(Request::method).toList();
    List<String> expected =
        switch (outcome) {
          case SUBMITTED -> List.of("POST", "POST");
          case MANUAL, AUTOGRANTED -> List.of("POST", "POST", "GET", "PATCH");
          case GRANTED, REFUSED -> List.of("POST", "POST", "GET", "PATCH", "POST", "PATCH");
        };
    assertEquals(expected, methods);
    assertEquals(
        "1A234B",
        MAPPER
            .readTree(requests.getFirst().body())
            .required("applicationContent")
            .required("provider")
            .required("officeCode")
            .asText());
    if (outcome == ApplicationCreationWorkflow.Outcome.GRANTED
        || outcome == ApplicationCreationWorkflow.Outcome.REFUSED) {
      assertTrue(requests.getLast().body().contains("\"overallDecision\":\"" + outcome + "\""));
    }
  }

  @Test
  void acceptsMixedCaseOutcome() {
    assertEquals(
        0, execute("create", "--count", "1", "--outcome", "MaNuAl", "--office-code", "1A234B"));
    assertEquals("{\"outcome\":\"MANUAL\"}", requests.getLast().body());
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 202})
  void submitsExistingDraftWithoutReplacingContent(int responseStatus) {
    submissionStatus = responseStatus;
    assertEquals(0, execute("create-draft", "--count", "1", "--office-code", "1A234B"));
    UUID applicationId = drafts.keySet().iterator().next();
    JsonNode draft = drafts.get(applicationId);
    JsonNode original = draft.deepCopy();
    ((com.fasterxml.jackson.databind.node.ObjectNode) draft)
        .put("evidenceMarker", "uploaded-through-api");
    requests.clear();

    assertEquals(0, execute("submit-draft", "--application-id", applicationId.toString()));
    assertEquals(1, requests.size());
    assertEquals("", requests.getFirst().body());
    assertEquals(original.required("applicationContent"), draft.required("applicationContent"));
    assertEquals("uploaded-through-api", draft.required("evidenceMarker").asText());
  }

  @Test
  void continuesBatchAndReturnsFailureExitCode() {
    failedDrafts = 1;
    assertEquals(1, execute("create", "--count", "2", "--office-code", "1A234B"));
    assertEquals(3, requests.size());
    assertEquals(1, drafts.size());
  }

  @Test
  void failedExistingDraftSubmissionReturnsFailureExitCode() {
    assertEquals(1, execute("submit-draft", "--application-id", UUID.randomUUID().toString()));
    assertEquals(1, requests.size());
  }

  @ParameterizedTest
  @ValueSource(
      strings = {"create-manual", "create-autogranted", "create-granted", "create-refused"})
  void rejectsRemovedCommands(String command) {
    assertEquals(2, execute(command, "--count", "1"));
    assertTrue(requests.isEmpty());
  }

  @ParameterizedTest
  @MethodSource("invalidArguments")
  void rejectsInvalidArgumentsBeforeSendingRequests(String[] arguments) {
    assertEquals(2, execute(arguments));
    assertTrue(requests.isEmpty());
  }

  static Stream<Arguments> invalidArguments() {
    return Stream.<String[]>of(
            new String[] {"create", "--count", "0", "--office-code", "1A234B"},
            new String[] {"create", "--count", "-1", "--office-code", "1A234B"},
            new String[] {"create", "--office-code", "1A234B"},
            new String[] {"create", "--count", "1"},
            new String[] {
              "create", "--count", "1", "--outcome", "unknown", "--office-code", "1A234B"
            },
            new String[] {"create", "--count", "1", "--office-code", "invalid"},
            new String[] {"create", "--count", "1", "--office-code", "1A234B,invalid"},
            new String[] {"create-draft", "--count", "0", "--office-code", "1A234B"},
            new String[] {"create-draft", "--count", "-1", "--office-code", "1A234B"},
            new String[] {"create-draft", "--office-code", "1A234B"},
            new String[] {"create-draft", "--count", "1"},
            new String[] {
              "create", "--count", "1", "--opponent-type", "company", "--office-code", "1A234B"
            },
            new String[] {
              "create", "--count", "1", "--opponent-count", "-1", "--office-code", "1A234B"
            },
            new String[] {
              "create-draft", "--count", "1", "--opponent-count", "-1", "--office-code", "1A234B"
            },
            new String[] {"create-draft", "--count", "1", "--office-code", "invalid"},
            new String[] {"submit-draft"},
            new String[] {"submit-draft", "--application-id", "not-a-uuid"})
        .map(arguments -> Arguments.of((Object) arguments));
  }

  @Test
  void helpShowsReplacementCommandsAndRetainsDecisionAndAssignment() {
    StringWriter output = new StringWriter();
    CommandLine command =
        new CommandLine(new DataAccessToolsCommand()).setOut(new PrintWriter(output));
    assertEquals(0, command.execute("applications", "--help"));
    assertTrue(output.toString().contains("create-draft"));
    assertTrue(output.toString().contains("submit-draft"));
    assertEquals(
        Set.of("create", "create-draft", "submit-draft", "make-decision", "assign"),
        command.getSubcommands().get("applications").getSubcommands().keySet());
    assertTrue(requests.isEmpty());
  }

  private JsonNode onlyDraftOpponents() {
    return drafts.values().iterator().next().required("applicationContent").required("opponents");
  }

  private List<String> requestedOfficeCodes() throws IOException {
    var officeCodes = new ArrayList<String>();
    for (var request : requests) {
      if (request.path().equals("/api/v0/application-drafts")) {
        officeCodes.add(
            MAPPER
                .readTree(request.body())
                .required("applicationContent")
                .required("provider")
                .required("officeCode")
                .asText());
      }
    }
    return officeCodes;
  }

  private int execute(String... arguments) {
    List<String> all =
        new ArrayList<>(
            List.of(
                "--api-url",
                "http://localhost:" + server.getAddress().getPort(),
                "--seed",
                "42",
                "applications"));
    all.addAll(List.of(arguments));
    return new CommandLine(new DataAccessToolsCommand())
        .setErr(new PrintWriter(new StringWriter()))
        .execute(all.toArray(String[]::new));
  }

  private void respond(HttpExchange exchange) throws IOException {
    String path = exchange.getRequestURI().getPath();
    String method = exchange.getRequestMethod();
    String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
    requests.add(new Request(method, path, body));
    if (path.equals("/api/v0/application-drafts") && method.equals("POST")) {
      if (failedDrafts > 0) {
        failedDrafts--;
        exchange.sendResponseHeaders(400, -1);
      } else {
        JsonNode draft = MAPPER.readTree(body);
        UUID applicationId = UUID.fromString(draft.required("id").asText());
        drafts.put(applicationId, draft);
        exchange
            .getResponseHeaders()
            .set("Location", "/api/v0/application-drafts/" + applicationId);
        exchange.sendResponseHeaders(201, -1);
      }
    } else if (path.startsWith("/api/v0/application-drafts/") && path.endsWith("/submit")) {
      UUID applicationId = UUID.fromString(path.split("/")[4]);
      exchange.getResponseHeaders().set("Location", "/api/v0/applications/" + applicationId);
      exchange.sendResponseHeaders(drafts.containsKey(applicationId) ? submissionStatus : 404, -1);
    } else if (method.equals("GET") && path.startsWith("/api/v0/applications/")) {
      UUID applicationId = UUID.fromString(path.split("/")[4]);
      JsonNode draft = drafts.get(applicationId);
      String response =
          "{\"laaReference\":\""
              + draft.required("laaReference").asText()
              + "\",\"proceedings\":[{\"proceedingId\":\""
              + draft
                  .required("applicationContent")
                  .required("proceedings")
                  .get(0)
                  .required("id")
                  .asText()
              + "\"}],\"version\":0}";
      byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(200, bytes.length);
      exchange.getResponseBody().write(bytes);
    } else if (path.endsWith("/auto-grant-outcome")
        || path.endsWith("/decision")
        || path.endsWith("/assign")) {
      exchange.sendResponseHeaders(200, -1);
    } else {
      exchange.sendResponseHeaders(400, -1);
    }
    exchange.close();
  }

  private record Request(String method, String path, String body) {}
}
