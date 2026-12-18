package uk.gov.justice.laa.dstew.access.pact;

import au.com.dius.pact.provider.junit5.HttpTestTarget;
import au.com.dius.pact.provider.junit5.PactVerificationContext;
import au.com.dius.pact.provider.junit5.PactVerificationInvocationContextProvider;
import au.com.dius.pact.provider.junitsupport.Provider;
import au.com.dius.pact.provider.junitsupport.State;
import au.com.dius.pact.provider.junitsupport.loader.PactBroker;
import java.net.URISyntaxException;
import java.util.Map;
import org.apache.hc.core5.http.HttpRequest;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.TestTemplate;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.http.HttpMethod;

/**
 * Pact provider verification entry point for {@code laa-data-access-api}.
 *
 * <p>Pulls every consumer pact selected for this provider from the broker, replays each interaction
 * against the real application on a random local port, and publishes the result back when broker
 * credentials are present (see the {@code pactTest} Gradle task).
 *
 * <p>Each {@code @State} method maps a string a consumer wrote in {@code .given("...")} onto a
 * {@link ProviderStates} method. The strings are the contract between teams: see {@link PactStates}
 * and {@code docs/pact-provider-states.md}.
 */
@Provider("laa-data-access-api")
@PactBroker
public class DataAccessApiProviderTests extends AbstractProviderPactTests {

  private static final String DEV_CASEWORKER_TOKEN = "Bearer swagger-caseworker-token";
  private static final String DEV_PROVIDER_TOKEN = "Bearer swagger-provider-token";

  @LocalServerPort private int port;

  @BeforeEach
  void setTarget(PactVerificationContext context) {
    context.setTarget(new HttpTestTarget("localhost", port));
  }

  /**
   * Replays one interaction. The injected request is modified before it is sent, which is the JUnit
   * 5 equivalent of a request filter.
   *
   * <p>Only the bearer token is replaced. Credentials are the one thing Pact's own guidance says
   * may be substituted at replay time, because a consumer cannot persist a valid token in its pact
   * file. Application document uploads require a provider token. Other requests use the dev
   * caseworker with a fixed Entra OID. All other headers are replayed unchanged.
   */
  @TestTemplate
  @ExtendWith(PactVerificationInvocationContextProvider.class)
  void pactVerificationTestTemplate(PactVerificationContext context, HttpRequest request)
      throws URISyntaxException {
    authorizeReplayRequest(request);
    context.verifyInteraction();
  }

  static void authorizeReplayRequest(HttpRequest request) throws URISyntaxException {
    boolean applicationDocumentUpload =
        HttpMethod.POST.matches(request.getMethod())
            && request.getUri().getPath().matches("/api/v0/applications/[^/]+/documents");
    request.setHeader(
        "Authorization", applicationDocumentUpload ? DEV_PROVIDER_TOKEN : DEV_CASEWORKER_TOKEN);
  }

  // ─── Applications ────────────────────────────────────────────────────────────

  /** Consumer: laa-civil-decide-api, GET applications. */
  @State(PactStates.APPLICATIONS_EXIST)
  public void applicationsExist() {
    states.applicationsExist();
  }

  /** Consumer: laa-apply-for-legal-aid, POST applications. */
  @State(PactStates.NO_MATCHING_SCA_APPLICATION_EXISTS)
  public void noMatchingSpecialChildrenActApplicationExists() {
    states.noMatchingSpecialChildrenActApplicationExists();
  }

  /** GET by id, PATCH, history, auto-grant outcome. */
  @State(PactStates.APPLICATION_SUBMITTED_EXISTS)
  public void submittedApplicationExists() {
    states.submittedApplicationExists();
  }

  /** PATCH decision, work-list unassign. */
  @State(PactStates.APPLICATION_ASSIGNED_EXISTS)
  public void applicationAssignedExists() {
    states.applicationAssignedExists();
  }

  /** Work-list assign, list filtered by auto-grant outcome. */
  @State(PactStates.APPLICATION_UNASSIGNED_EXISTS)
  public void applicationUnassignedExists() {
    states.applicationUnassignedExists();
  }

  /** GET certificate, history with a decision. */
  @State(PactStates.APPLICATION_GRANTED_EXISTS)
  public void applicationGrantedExists() {
    states.applicationGrantedExists();
  }

  /** GET notes. */
  @State(PactStates.APPLICATION_WITH_NOTES_EXISTS)
  public void applicationWithNotesExists() {
    states.applicationWithNotesExists();
  }

  /** GET by id with a linked group, unlink, make-lead. */
  @State(PactStates.APPLICATIONS_LINKED)
  public void applicationsLinked() {
    states.applicationsLinked();
  }

  /** Any application endpoint expecting 404. */
  @State(PactStates.NO_APPLICATION_WITH_ID)
  public void noApplicationWithId() {
    states.noApplicationWithId();
  }

  /**
   * POST application-drafts/{id}/submit, POST applications/{id}/documents on a draft. Creates a
   * fresh draft and returns its generated {@code applicationId} for injection, so no two
   * interactions that change a draft share one.
   */
  @State(PactStates.NEW_APPLICATION_DRAFT_EXISTS)
  public Map<String, Object> newApplicationDraftExists() {
    return states.newApplicationDraftExists();
  }

  /**
   * POST applications/{id}/link. Creates two fresh submitted applications in no linked group and
   * returns {@code applicationId} (for the path) and {@code leadApplicationId} (for the body) for
   * injection, so no two interactions that link share a pair.
   */
  @State(PactStates.NEW_UNLINKED_APPLICATIONS_EXIST)
  public Map<String, Object> newUnlinkedApplicationsExist() {
    return states.newUnlinkedApplicationsExist();
  }

  // ─── Work list ───────────────────────────────────────────────────────────────

  /** GET work-list. */
  @State(PactStates.WORK_LIST_ITEMS_EXIST)
  public void workListItemsExist() {
    states.workListItemsExist();
  }

  // ─── Prior authorities ───────────────────────────────────────────────────────

  /** GET draft. Requests that change a draft use {@link #newPriorAuthorityDraftExists()}. */
  @State(PactStates.PRIOR_AUTHORITY_DRAFT_EXISTS)
  public void priorAuthorityDraftExists() {
    states.priorAuthorityDraftExists();
  }

  /** GET submitted, work-list assign. */
  @State(PactStates.PRIOR_AUTHORITY_SUBMITTED_EXISTS)
  public void priorAuthoritySubmittedExists() {
    states.priorAuthoritySubmittedExists();
  }

  /** PATCH decision, work-list unassign. */
  @State(PactStates.PRIOR_AUTHORITY_ASSIGNED_EXISTS)
  public void priorAuthorityAssignedExists() {
    states.priorAuthorityAssignedExists();
  }

  /** GET decided, PATCH decision expecting 409. */
  @State(PactStates.PRIOR_AUTHORITY_DECIDED_EXISTS)
  public void priorAuthorityDecidedExists() {
    states.priorAuthorityDecidedExists();
  }

  /**
   * GET a document. Returns {@code documentId} for Pact to inject into the consumer's request path,
   * since the service generates document identifiers. Requests that change or delete a document use
   * {@link #newPriorAuthorityDraftWithDocumentExists()}.
   */
  @State(PactStates.PRIOR_AUTHORITY_WITH_DOCUMENT_EXISTS)
  public Map<String, Object> priorAuthorityWithDocumentExists() {
    return states.priorAuthorityWithDocumentExists();
  }

  /**
   * PUT draft, POST submit, POST documents. Creates a fresh draft for this interaction and returns
   * {@code priorAuthorityId} and {@code applicationId} for Pact to inject, so the request cannot
   * disturb the fixed-ID states or any other interaction.
   */
  @State(PactStates.NEW_PRIOR_AUTHORITY_DRAFT_EXISTS)
  public Map<String, Object> newPriorAuthorityDraftExists() {
    return states.newPriorAuthorityDraftExists();
  }

  /**
   * PATCH and DELETE a document. Creates a fresh draft with one uploaded document and returns
   * {@code priorAuthorityId}, {@code applicationId} and {@code documentId} for Pact to inject.
   */
  @State(PactStates.NEW_PRIOR_AUTHORITY_DRAFT_WITH_DOCUMENT_EXISTS)
  public Map<String, Object> newPriorAuthorityDraftWithDocumentExists() {
    return states.newPriorAuthorityDraftWithDocumentExists();
  }

  /** Any prior authority endpoint expecting 404. */
  @State(PactStates.NO_PRIOR_AUTHORITY_WITH_ID)
  public void noPriorAuthorityWithId() {
    states.noPriorAuthorityWithId();
  }

  /** GET application by id expecting its prior authorities. */
  @State(PactStates.APPLICATION_WITH_PRIOR_AUTHORITIES)
  public void applicationWithPriorAuthorities() {
    states.applicationWithPriorAuthorities();
  }
}
