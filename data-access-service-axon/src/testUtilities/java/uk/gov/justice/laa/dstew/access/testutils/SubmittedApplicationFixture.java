package uk.gov.justice.laa.dstew.access.testutils;

import java.time.Instant;
import java.util.UUID;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.controller.application.SaveApplicationDraftCommandMapper;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest;
import uk.gov.justice.laa.dstew.access.model.SaveApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.model.SubmitApplicationDraftResponse;

/** Creates submitted applications through the draft workflow. */
public final class SubmittedApplicationFixture {
  private SubmittedApplicationFixture() {}

  public static UUID create(
      TestRestTemplate client, String baseUrl, HttpHeaders headers, ApplicationCreateRequest data) {
    ResponseEntity<SaveApplicationDraftResponse> saved =
        client.postForEntity(
            baseUrl + "/api/v0/application-drafts",
            new HttpEntity<>(draft(data), headers),
            SaveApplicationDraftResponse.class);
    if (saved.getStatusCode() != HttpStatus.CREATED || saved.getBody() == null) {
      throw new AssertionError("Draft creation failed: " + saved);
    }
    UUID id = saved.getBody().getApplicationId();
    ResponseEntity<SubmitApplicationDraftResponse> submitted =
        client.postForEntity(
            baseUrl + "/api/v0/application-drafts/" + id + "/submit",
            new HttpEntity<>(headers),
            SubmitApplicationDraftResponse.class);
    if ((submitted.getStatusCode() != HttpStatus.OK
            && submitted.getStatusCode() != HttpStatus.ACCEPTED)
        || submitted.getBody() == null
        || !id.equals(submitted.getBody().getApplicationId())) {
      throw new AssertionError("Draft submission failed: " + submitted);
    }
    return id;
  }

  public static void create(
      CreateApplicationDraftUseCase createDraft,
      SubmitApplicationDraftUseCase submitDraft,
      SaveApplicationDraftCommandMapper mapper,
      ApplicationCreateRequest data) {
    UUID id = data.getId();
    if (!createDraft.execute(mapper.toCreateCommand(draft(data), 1))) {
      throw new IllegalStateException("Draft projection for application " + id + " timed out");
    }
    if (!submitDraft.submit(new SubmitApplicationDraftCommand(id, Instant.now()))) {
      throw new IllegalStateException("Submission projection for application " + id + " timed out");
    }
  }

  /** Copies all fixture fields into a draft request, including intentionally invalid values. */
  public static CreateApplicationDraftRequest draft(ApplicationCreateRequest data) {
    return CreateApplicationDraftRequest.builder()
        .id(data.getId())
        .status(data.getStatus())
        .laaReference(data.getLaaReference())
        .applicationContent(data.getApplicationContent())
        .potentialDuplicates(data.getPotentialDuplicates())
        .build();
  }
}
