package uk.gov.justice.laa.dstew.access.pact;

import static org.assertj.core.api.Assertions.assertThat;

import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.StateChangeAction;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.entity.mime.MultipartEntityBuilder;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.core5.http.ContentType;
import org.awaitility.Awaitility;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpStatus;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftExistsQuery;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.document.DeletePriorAuthorityDocumentUseCase;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityResult;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadModel;
import uk.gov.justice.laa.dstew.access.query.application.FindApplicationByIdQuery;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.FindPriorAuthorityByPriorAuthorityIdQuery;
import uk.gov.justice.laa.dstew.access.query.lifecycle.LifecycleStreamReader;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;

/**
 * Runs on every build without the broker (Gradle task {@code pactBootCheck}, wired into {@code
 * check}). It boots the Pact provider context on a PostgreSQL Testcontainer and exercises every
 * provider state, so a renamed use case, a broken profile, or a seeding helper that no longer
 * satisfies the domain rules fails the pull request rather than the next consumer-triggered
 * verification.
 *
 * <p>It checks that a replay can upload to a seeded application draft. It does not replay any
 * consumer contract. That is what {@link DataAccessApiProviderTests} does, with the broker.
 */
class PactProviderBootCheckTest extends AbstractProviderPactTests {

  @LocalServerPort private int port;

  @Autowired private QueryGateway queryGateway;
  @Autowired private LifecycleStreamReader lifecycleStreamReader;
  @Autowired private DeletePriorAuthorityDocumentUseCase deleteDocumentUseCase;
  @Autowired private AuthenticatedCallerFactory authenticatedCallerFactory;

  @Test
  void everyApplicationStateCanBeSeeded() {
    states.applicationsExist();
    states.noMatchingSpecialChildrenActApplicationExists();
    states.submittedApplicationExists();
    states.applicationAssignedExists();
    states.applicationUnassignedExists();
    states.applicationGrantedExists();
    states.applicationWithNotesExists();
    states.applicationsLinked();
    states.noApplicationWithId();
    states.workListItemsExist();
    assertThat(states.newApplicationDraftExists()).containsKey("applicationId");
    assertThat(states.newUnlinkedApplicationsExist())
        .containsKeys("applicationId", "leadApplicationId");
  }

  @Test
  void everyPriorAuthorityStateCanBeSeeded() {
    states.priorAuthorityDraftExists();
    states.priorAuthoritySubmittedExists();
    states.priorAuthorityAssignedExists();
    states.priorAuthorityDecidedExists();
    Map<String, Object> injected = states.priorAuthorityWithDocumentExists();
    assertThat(injected).containsKey("documentId");
    states.noPriorAuthorityWithId();
    states.applicationWithPriorAuthorities();
    assertThat(states.newPriorAuthorityDraftExists())
        .containsKeys("priorAuthorityId", "applicationId");
    assertThat(states.newPriorAuthorityDraftWithDocumentExists())
        .containsKeys("priorAuthorityId", "applicationId", "documentId");
  }

  @Test
  void freshApplicationDraftStateCreatesAnotherDraftEveryTime() {
    // Consumers submit and upload against it, so no two interactions may share one.
    UUID first = applicationDraft(states.newApplicationDraftExists());
    UUID second = applicationDraft(states.newApplicationDraftExists());

    assertThat(first).isNotEqualTo(second);
    assertThat(draftExists(first)).isTrue();
    assertThat(draftExists(second)).isTrue();
  }

  @Test
  void replayCanUploadDocumentToFreshApplicationDraft() throws Exception {
    UUID applicationId = applicationDraft(states.newApplicationDraftExists());
    HttpPost request =
        new HttpPost(
            "http://localhost:" + port + "/api/v0/applications/" + applicationId + "/documents");
    request.setHeader("X-Service-Name", "CIVIL_APPLY");
    request.setEntity(
        MultipartEntityBuilder.create()
            .addBinaryBody("file", new byte[] {1}, ContentType.APPLICATION_PDF, "evidence.pdf")
            .addTextBody("documentType", "GATEWAY_EVIDENCE")
            .build());
    DataAccessApiProviderTests.authorizeReplayRequest(request);

    try (var client = HttpClients.createDefault()) {
      client.execute(
          request,
          response -> {
            assertThat(response.getCode()).isEqualTo(HttpStatus.CREATED.value());
            assertThat(ContentType.parse(response.getEntity().getContentType()).getMimeType())
                .isEqualTo(ContentType.APPLICATION_JSON.getMimeType());
            return null;
          });
    }
  }

  @Test
  void freshUnlinkedApplicationsStateCreatesTwoStandaloneApplicationsEveryTime() {
    // Consumers link these, so no two interactions may share a pair.
    Map<String, Object> first = states.newUnlinkedApplicationsExist();
    Map<String, Object> second = states.newUnlinkedApplicationsExist();

    assertThat(first.get("applicationId")).isNotEqualTo(first.get("leadApplicationId"));
    assertThat(first.get("applicationId")).isNotEqualTo(second.get("applicationId"));
    for (String key : List.of("applicationId", "leadApplicationId")) {
      ApplicationReadModel application = application(first, key);
      assertThat(application).isNotNull();
      assertThat(application.getLinkedGroupId()).isNull();
    }
  }

  @Test
  void submittedApplicationStateStartsFromDraft() {
    UUID applicationId =
        UUID.fromString((String) states.newUnlinkedApplicationsExist().get("applicationId"));

    Awaitility.await()
        .atMost(ApplicationStateSeeder.PROJECTION_WAIT)
        .pollInterval(ApplicationStateSeeder.POLL_INTERVAL)
        .untilAsserted(
            () ->
                assertThat(lifecycleStreamReader.read(applicationId))
                    .extracting(EventMessage::payload)
                    .anyMatch(ApplicationDraftStartedEvent.class::isInstance));
  }

  @Test
  void everyStateIsIdempotent() {
    // A state may run several times in one verification run; the second pass must be a no-op.
    states.applicationGrantedExists();
    states.applicationGrantedExists();
    states.priorAuthorityDecidedExists();
    states.priorAuthorityDecidedExists();
    assertThat(states.priorAuthorityWithDocumentExists())
        .isEqualTo(states.priorAuthorityWithDocumentExists());
  }

  @Test
  void freshPriorAuthorityStatesCreateAnotherDraftEveryTime() {
    // Consumers submit, update and upload against these, so no two interactions may share one.
    Map<String, Object> first = states.newPriorAuthorityDraftExists();
    Map<String, Object> second = states.newPriorAuthorityDraftExists();
    Map<String, Object> withDocument = states.newPriorAuthorityDraftWithDocumentExists();

    assertThat(first.get("priorAuthorityId")).isNotEqualTo(second.get("priorAuthorityId"));
    assertThat(withDocument.get("priorAuthorityId")).isNotEqualTo(second.get("priorAuthorityId"));
    assertThat(first.get("applicationId")).isEqualTo(PactIds.APPLICATION_PA_PARENT.toString());
    assertThat(priorAuthority(second).status()).isEqualTo(PriorAuthorityStateSeeder.DRAFT_STATUS);
    assertThat(priorAuthority(withDocument).uploadedDocuments())
        .singleElement()
        .satisfies(
            document -> {
              assertThat(document.documentId().toString())
                  .isEqualTo(withDocument.get("documentId"));
              assertThat(document.deleted()).isFalse();
            });
  }

  @Test
  void documentStateHandsOutAnActiveDocumentAfterDeletion() {
    // A consumer that deletes a005's document must not leave the state injecting a dead ID.
    UUID priorAuthorityId = PactIds.PRIOR_AUTHORITY_WITH_DOCUMENT;
    UUID before =
        UUID.fromString((String) states.priorAuthorityWithDocumentExists().get("documentId"));

    deleteDocumentUseCase.execute(
        priorAuthorityId, before, authenticatedCallerFactory.currentCaller());
    Awaitility.await()
        .atMost(ApplicationStateSeeder.PROJECTION_WAIT)
        .pollInterval(ApplicationStateSeeder.POLL_INTERVAL)
        .until(
            () ->
                find(priorAuthorityId).uploadedDocuments().stream()
                    .anyMatch(
                        document -> before.equals(document.documentId()) && document.deleted()));

    UUID after =
        UUID.fromString((String) states.priorAuthorityWithDocumentExists().get("documentId"));
    assertThat(after).isNotEqualTo(before);
    assertThat(find(priorAuthorityId).uploadedDocuments())
        .anySatisfy(
            document -> {
              assertThat(document.documentId()).isEqualTo(after);
              assertThat(document.deleted()).isFalse();
            });
  }

  private PriorAuthorityResult priorAuthority(Map<String, Object> injected) {
    return find(UUID.fromString((String) injected.get("priorAuthorityId")));
  }

  private ApplicationReadModel application(Map<String, Object> injected, String key) {
    return queryGateway
        .query(
            new FindApplicationByIdQuery(UUID.fromString((String) injected.get(key))),
            ApplicationReadModel.class)
        .join();
  }

  private static UUID applicationDraft(Map<String, Object> injected) {
    return UUID.fromString((String) injected.get("applicationId"));
  }

  private PriorAuthorityResult find(UUID priorAuthorityId) {
    return queryGateway
        .query(
            new FindPriorAuthorityByPriorAuthorityIdQuery(priorAuthorityId),
            PriorAuthorityResult.class)
        .join();
  }

  @Test
  void everyCatalogueStateHasHandler() throws IllegalAccessException {
    Set<String> catalogue = catalogueStrings();
    Set<String> handled =
        Arrays.stream(DataAccessApiProviderTests.class.getMethods())
            .map(method -> method.getAnnotation(State.class))
            .filter(state -> state != null && state.action() == StateChangeAction.SETUP)
            .flatMap(state -> Arrays.stream(state.value()))
            .collect(Collectors.toSet());
    assertThat(handled).containsExactlyInAnyOrderElementsOf(catalogue);
  }

  private static Set<String> catalogueStrings() throws IllegalAccessException {
    List<Field> fields =
        Arrays.stream(PactStates.class.getDeclaredFields())
            .filter(field -> Modifier.isStatic(field.getModifiers()))
            .filter(field -> field.getType() == String.class)
            .toList();
    Set<String> strings = new java.util.HashSet<>();
    for (Field field : fields) {
      field.setAccessible(true);
      strings.add((String) field.get(null));
    }
    return strings;
  }

  private boolean draftExists(UUID applicationId) {
    return queryGateway.query(new ApplicationDraftExistsQuery(applicationId), Boolean.class).join();
  }
}
