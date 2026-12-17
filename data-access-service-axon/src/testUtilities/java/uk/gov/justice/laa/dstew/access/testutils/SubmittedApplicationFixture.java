package uk.gov.justice.laa.dstew.access.testutils;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.controller.application.SaveApplicationDraftCommandMapper;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest;
import uk.gov.justice.laa.dstew.access.model.SaveApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.model.SubmitApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

/** Creates submitted applications through the draft workflow. */
public final class SubmittedApplicationFixture {
  public static final String SEED_TOKEN_PREFIX = "test-draft-seeder-";

  private SubmittedApplicationFixture() {}

  public static UUID create(
      TestRestTemplate client, String baseUrl, HttpHeaders headers, ApplicationCreateRequest data) {
    HttpHeaders draftHeaders = new HttpHeaders();
    draftHeaders.putAll(headers);
    draftHeaders.setBearerAuth(SEED_TOKEN_PREFIX + office(data));
    return createWithHeaders(client, baseUrl, draftHeaders, data);
  }

  /** Creates and submits a draft using the supplied authentication headers. */
  public static UUID createWithHeaders(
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
    var previous = SecurityContextHolder.getContext();
    var context = SecurityContextHolder.createEmptyContext();
    Jwt jwt =
        Jwt.withTokenValue("draft-seeder")
            .header("alg", "none")
            .subject("draft-seeder")
            .claim("oid", "11111111-1111-1111-1111-111111111111")
            .claim("scp", "access_as_provider")
            .claim("LAA_ACCOUNTS", List.of(office(data)))
            .build();
    context.setAuthentication(
        new JwtAuthenticationToken(
            jwt, List.of(new SimpleGrantedAuthority("APPROLE_LAA_CASEWORKER"))));
    try {
      SecurityContextHolder.setContext(context);
      AuthenticatedCaller caller = AuthenticatedCallerFixture.providerForOffice(office(data));
      createDraft.execute(mapper.toCreateCommand(draft(data), 1, caller));
      submitDraft.submit(new SubmitApplicationDraftCommand(data.getId(), Instant.now(), caller));
    } finally {
      SecurityContextHolder.setContext(previous);
    }
  }

  private static String office(ApplicationCreateRequest data) {
    return (String) ((Map<?, ?>) data.getApplicationContent().get("provider")).get("officeCode");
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
