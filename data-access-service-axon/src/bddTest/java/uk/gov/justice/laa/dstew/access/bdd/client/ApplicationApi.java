package uk.gov.justice.laa.dstew.access.bdd.client;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import uk.gov.justice.laa.dstew.access.bdd.support.ApiClient;
import uk.gov.justice.laa.dstew.access.bdd.support.ApiResponse;
import uk.gov.justice.laa.dstew.access.bdd.support.HttpPolling;

public final class ApplicationApi {
  private final ApiClient apiClient;
  private final HttpPolling polling;

  public ApplicationApi(ApiClient apiClient, HttpPolling polling) {
    this.apiClient = apiClient;
    this.polling = polling;
  }

  public ApiResponse createDraft(Object draft) {
    return apiClient.post("/api/v0/application-drafts", draft);
  }

  /** Sends a V1 request to create an Application draft. */
  public ApiResponse createDraftV1(Object draft) {
    return apiClient.post("/api/v1/applications", draft);
  }

  /** Replaces a V1 draft using the version in the request body. */
  public ApiResponse updateDraftV1(UUID applicationId, Object draft) {
    return apiClient.put("/api/v1/applications/" + applicationId, draft);
  }

  /** Submits the V1 draft at the supplied version. */
  public ApiResponse submitDraftV1(UUID applicationId, long version) {
    return apiClient.post(
        "/api/v1/applications/" + applicationId + "/submit", Map.of("version", version));
  }

  public ApiResponse submitDraft(UUID applicationId) {
    return apiClient.post("/api/v0/application-drafts/" + applicationId + "/submit");
  }

  public ApiResponse uploadDocument(UUID applicationId, String fileName, byte[] contents) {
    return apiClient.postMultipart(
        "/api/v0/applications/" + applicationId + "/documents",
        fileName,
        contents,
        Map.of("documentType", "GATEWAY_EVIDENCE"));
  }

  public ApiResponse get(UUID applicationId) {
    return apiClient.get("/api/v0/applications/" + applicationId);
  }

  public ApiResponse getV1(UUID applicationId) {
    return apiClient.get("/api/v1/applications/" + applicationId);
  }

  public ApiResponse awaitSubmitted(UUID applicationId) {
    return polling.awaitGet(
        "/api/v0/applications/" + applicationId,
        response -> "APPLICATION_SUBMITTED".equals(response.body().path("status").asText()));
  }

  public ApiResponse recordAutoGrantOutcome(UUID applicationId, String outcome) {
    return apiClient.patch(
        "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
        java.util.Map.of("outcome", outcome));
  }

  public ApiResponse awaitAutoGrantOutcome(UUID applicationId, String outcome) {
    return polling.awaitGet(
        "/api/v0/applications/" + applicationId,
        response -> outcome.equals(response.body().path("autoGranted").asText()));
  }

  public ApiResponse decide(UUID applicationId, Object decision) {
    return apiClient.patch("/api/v0/applications/" + applicationId + "/decision", decision);
  }

  public ApiResponse awaitDecision(UUID applicationId, String decision) {
    return polling.awaitGet(
        "/api/v0/applications/" + applicationId,
        response -> decision.equals(response.body().path("decisionStatus").asText()));
  }

  public ApiResponse awaitApplication(UUID applicationId, Predicate<ApiResponse> condition) {
    return polling.awaitGet("/api/v0/applications/" + applicationId, condition);
  }

  public ApiResponse addNote(UUID applicationId, String note) {
    return apiClient.post(
        "/api/v0/applications/" + applicationId + "/notes", Map.of("notes", note));
  }

  public ApiResponse awaitNotes(UUID applicationId, Predicate<ApiResponse> condition) {
    return polling.awaitGet("/api/v0/applications/" + applicationId + "/notes", condition);
  }

  public ApiResponse link(UUID applicationId, UUID targetApplicationId, String linkedGroupVersion) {
    Map<String, Object> body = new LinkedHashMap<>();
    body.put("applicationId", targetApplicationId.toString());
    body.put("linkType", "FAMILY");
    if (linkedGroupVersion != null) body.put("linkedGroupVersion", linkedGroupVersion);
    return apiClient.post("/api/v0/applications/" + applicationId + "/link", body);
  }

  public ApiResponse unlink(UUID applicationId, String linkedGroupVersion) {
    return apiClient.post(
        "/api/v0/applications/" + applicationId + "/unlink",
        Map.of("linkedGroupVersion", linkedGroupVersion));
  }

  public ApiResponse makeLead(UUID applicationId, String linkedGroupVersion) {
    return apiClient.post(
        "/api/v0/applications/" + applicationId + "/make-lead",
        Map.of("linkedGroupVersion", linkedGroupVersion));
  }
}
