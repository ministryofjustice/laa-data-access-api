package uk.gov.justice.laa.dstew.access.controller.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftUseCase;
import uk.gov.justice.laa.dstew.access.model.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest;
import uk.gov.justice.laa.dstew.access.model.SaveApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.model.SubmitApplicationDraftResponse;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCallerFactory;
import uk.gov.justice.laa.dstew.access.testutils.AuthenticatedCallerFixture;

/** Verifies that each controller endpoint delegates to the appropriate use case. */
@ExtendWith(MockitoExtension.class)
class ApplicationDraftCommandControllerTest {

  @Mock private CreateApplicationDraftUseCase createUseCase;
  @Mock private SubmitApplicationDraftUseCase submitUseCase;
  @Mock private SaveApplicationDraftCommandMapper saveCommandMapper;
  @Mock private SubmitApplicationDraftCommandMapper submitCommandMapper;
  @Mock private AuthenticatedCallerFactory callerFactory;

  @InjectMocks private ApplicationDraftCommandController controller;

  @BeforeEach
  void setUp() {
    RequestContextHolder.setRequestAttributes(
        new ServletRequestAttributes(new MockHttpServletRequest()));
    when(callerFactory.currentCaller())
        .thenReturn(AuthenticatedCallerFixture.providerForOffice("1A001B"));
  }

  @AfterEach
  void tearDown() {
    RequestContextHolder.resetRequestAttributes();
  }

  @Test
  void givenProjectedResult_whenSaveApplicationDraft_thenReturnsCreatedResponse() {
    UUID applicationId = UUID.randomUUID();
    CreateApplicationDraftRequest request =
        new CreateApplicationDraftRequest(
            ApplicationStatus.APPLICATION_SUBMITTED,
            Map.of("key", "value"),
            "LAA-123",
            applicationId);
    CreateApplicationDraftCommand command =
        new CreateApplicationDraftCommand(
            applicationId,
            null,
            null,
            Map.of(),
            "{}",
            1,
            "BaseCivilApplication.json",
            Instant.now(),
            List.of(),
            AuthenticatedCallerFixture.providerForOffice("1A001B"));
    when(saveCommandMapper.toCreateCommand(
            request, 1, AuthenticatedCallerFixture.providerForOffice("1A001B")))
        .thenReturn(command);

    ResponseEntity<SaveApplicationDraftResponse> response =
        controller.saveApplicationDraft(null, request, 1);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CREATED);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getApplicationId()).isEqualTo(applicationId);
    assertThat(response.getBody().getSavedAt().getOffset()).isEqualTo(ZoneOffset.UTC);
    assertThat(response.getHeaders().getLocation()).isNotNull();
    assertThat(response.getHeaders().getLocation().getPath())
        .isEqualTo("/api/v0/application-drafts/" + applicationId);
    verify(createUseCase).execute(command);
  }

  @Test
  void givenCommand_whenSubmitApplicationDraft_thenReturnsOkResponse() {
    UUID applicationId = UUID.randomUUID();
    SubmitApplicationDraftCommand command =
        new SubmitApplicationDraftCommand(
            applicationId, Instant.now(), AuthenticatedCallerFixture.providerForOffice("1A001B"));
    when(submitCommandMapper.toSubmitCommand(
            applicationId, AuthenticatedCallerFixture.providerForOffice("1A001B")))
        .thenReturn(command);

    ResponseEntity<SubmitApplicationDraftResponse> response =
        controller.submitApplicationDraft(null, applicationId);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    assertThat(response.getBody()).isNotNull();
    assertThat(response.getBody().getApplicationId()).isEqualTo(applicationId);
    assertThat(response.getBody().getSubmittedAt().getOffset()).isEqualTo(ZoneOffset.UTC);
    assertThat(response.getHeaders().getLocation()).isNotNull();
    assertThat(response.getHeaders().getLocation().getPath())
        .isEqualTo("/api/v0/applications/" + applicationId);
  }
}
