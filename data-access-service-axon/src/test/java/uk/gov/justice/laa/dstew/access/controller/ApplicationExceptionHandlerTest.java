package uk.gov.justice.laa.dstew.access.controller;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowable;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.Logger;
import ch.qos.logback.classic.spi.ILoggingEvent;
import ch.qos.logback.core.read.ListAppender;
import java.net.URI;
import java.util.List;
import java.util.UUID;
import org.axonframework.modelling.ConcurrencyException;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.HttpStatus;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.mock.http.MockHttpInputMessage;
import org.springframework.security.oauth2.client.ClientAuthorizationException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.validation.BindingResult;
import org.springframework.validation.FieldError;
import org.springframework.web.bind.MethodArgumentNotValidException;
import tools.jackson.core.JacksonException;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.exc.MismatchedInputException;
import tools.jackson.databind.json.JsonMapper;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.route.ApplicationLinkConflictException;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssignmentConflictException;
import uk.gov.justice.laa.dstew.access.config.jackson.DecisionTimeRequestedMixin;
import uk.gov.justice.laa.dstew.access.exception.ApplicationAutoGrantOutcomeConflictException;
import uk.gov.justice.laa.dstew.access.exception.ApplicationCreationConflictException;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;
import uk.gov.justice.laa.dstew.access.exception.ConcurrentWriteConflictException;
import uk.gov.justice.laa.dstew.access.exception.FileConflictException;
import uk.gov.justice.laa.dstew.access.exception.FileLengthRequiredException;
import uk.gov.justice.laa.dstew.access.exception.InvalidApplicationStateException;
import uk.gov.justice.laa.dstew.access.exception.LinkedApplicationGroupVersionConflictException;
import uk.gov.justice.laa.dstew.access.exception.OpaUnavailableException;
import uk.gov.justice.laa.dstew.access.exception.PriorAuthorityCreationConflictException;
import uk.gov.justice.laa.dstew.access.exception.PriorAuthorityStatusConflictException;
import uk.gov.justice.laa.dstew.access.exception.PriorAuthorityVersionConflictException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.exception.VirusDetectedException;
import uk.gov.justice.laa.dstew.access.exception.VirusScanException;
import uk.gov.justice.laa.dstew.access.model.DecisionTimeRequested;
import uk.gov.justice.laa.dstew.access.model.MakePriorAuthorityDecisionRequest;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.query.application.history.ApplicationHistoryIntegrityException;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

class ApplicationExceptionHandlerTest {

  private final ErrorReporter errorReporter = mock(ErrorReporter.class);
  private final ApplicationExceptionHandler handler =
      new ApplicationExceptionHandler(errorReporter);
  private final Logger logger = (Logger) LoggerFactory.getLogger(ApplicationExceptionHandler.class);
  private final ListAppender<ILoggingEvent> logEvents = new ListAppender<>();

  @BeforeEach
  void attachLogAppender() {
    logEvents.start();
    logger.addAppender(logEvents);
  }

  @AfterEach
  void detachLogAppender() {
    logger.detachAppender(logEvents);
    logEvents.stop();
  }

  /**
   * Asserts the logging rule from {@code docs/observability-sentry-policy.md} for handlers that log
   * directly: a handler returning a 4xx response must log at {@code WARN} only (breadcrumb, no
   * Sentry event). Handlers that return a 5xx response report via {@link ErrorReporter} instead of
   * logging directly (see the {@code *AndReports} tests below).
   */
  private void assertLoggedAtWarnForClientError() {
    assertThat(logEvents.list).isNotEmpty();
    assertThat(logEvents.list)
        .allSatisfy(event -> assertThat(event.getLevel()).isEqualTo(Level.WARN));
  }

  @Test
  void givenValidationFailure_whenHandled_thenReturnsPublicProblemDetailsAndErrors() {
    var response =
        handler.handleValidationException(
            new ValidationException(List.of("Exactly one application ID must be provided")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail()).isEqualTo("Generic Validation Error");
    assertThat(response.getBody().getProperties())
        .containsEntry("errors", List.of("Exactly one application ID must be provided"));
    assertThat(response.getBody().toString()).doesNotContain("Axon");
  }

  @Test
  void givenUnreadableBodyWithPath_whenHandled_thenReturnsValidationProblemWithFieldPath() {
    var mapper =
        JsonMapper.builder()
            .addMixIn(DecisionTimeRequested.class, DecisionTimeRequestedMixin.class)
            .build();
    var cause =
        catchThrowable(
            () ->
                mapper.readValue(
                    "{\"expert\":{\"grantedTime\":{\"hours\":2.5,\"minutes\":0}}}",
                    MakePriorAuthorityDecisionRequest.class));
    assertThat(cause).isInstanceOf(MismatchedInputException.class);

    var exception =
        new HttpMessageNotReadableException("bad", cause, new MockHttpInputMessage(new byte[0]));
    var response = handler.handleHttpMessageNotReadableException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody().getDetail()).isEqualTo("Generic Validation Error");
    assertThat(response.getBody().getProperties())
        .containsEntry("errors", List.of("expert.grantedTime.hours: invalid value"));
  }

  @Test
  void givenUnreadableBodyWithoutPath_whenHandled_thenReturnsGenericMessage() {
    var exception =
        new HttpMessageNotReadableException("bad", null, new MockHttpInputMessage(new byte[0]));

    var response = handler.handleHttpMessageNotReadableException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody().getProperties())
        .containsEntry("errors", List.of("Request body is missing or malformed"));
  }

  @Test
  void givenUnreadableBodyWithArrayIndex_whenHandled_thenFormatsPathWithoutExtraDot() {
    var mapper =
        JsonMapper.builder()
            .addMixIn(DecisionTimeRequested.class, DecisionTimeRequestedMixin.class)
            .build();
    var cause =
        catchThrowable(
            () ->
                mapper.readValue(
                    "[{\"hours\":2.5,\"minutes\":0}",
                    new TypeReference<List<DecisionTimeRequested>>() {}));
    assertThat(cause).isInstanceOf(MismatchedInputException.class);

    var exception =
        new HttpMessageNotReadableException("bad", cause, new MockHttpInputMessage(new byte[0]));
    var response = handler.handleHttpMessageNotReadableException(exception);

    assertThat(response.getBody().getProperties())
        .containsEntry("errors", List.of("[0].hours: invalid value"));
  }

  @Test
  void givenUnreadableBodyWithEmptyPath_whenHandled_thenReturnsGenericMessage() {
    var mapper = JsonMapper.builder().build();
    var cause =
        catchThrowable(() -> mapper.readValue("{", MakePriorAuthorityDecisionRequest.class));
    assertThat(cause).isInstanceOf(JacksonException.class);
    var exception =
        new HttpMessageNotReadableException("bad", cause, new MockHttpInputMessage(new byte[0]));

    var response = handler.handleHttpMessageNotReadableException(exception);

    assertThat(response.getBody().getProperties())
        .containsEntry("errors", List.of("Request body is missing or malformed"));
  }

  @Test
  void givenInvalidPagination_whenHandled_thenReturnsValidationResponse() {
    var response =
        handler.handleIllegalArgumentException(
            new IllegalArgumentException("pageSize cannot be more than 100"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getProperties())
        .containsEntry("errors", List.of("pageSize cannot be more than 100"));
  }

  @Test
  void givenBodyValidationErrorWithSubmittedMarker_whenHandled_thenWarnLogExcludesMarker() {
    String marker = "PII_MARKER_CLIENT_VALUE";
    MethodArgumentNotValidException exception = mock(MethodArgumentNotValidException.class);
    BindingResult bindingResult = mock(BindingResult.class);
    FieldError fieldError =
        new FieldError("request", "clientFirstName", "must not equal " + marker);
    when(exception.getBindingResult()).thenReturn(bindingResult);
    when(bindingResult.getFieldErrors()).thenReturn(List.of(fieldError));

    var response = handler.handleMethodArgumentNotValidException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertLoggedAtWarnForClientError();
    assertThat(logEvents.list.getLast().getFormattedMessage())
        .contains("Request body validation failed: errorCount=1, fields=[clientFirstName]")
        .doesNotContain(marker);
  }

  @Test
  void givenMissingResource_whenHandled_thenReturnsNotFoundWithoutImplementationDetails() {
    UUID applicationId = UUID.randomUUID();

    var response =
        handler.handleResourceNotFoundException(
            new ResourceNotFoundException("No application found with id: " + applicationId));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo("No application found with id: " + applicationId)
        .doesNotContain("Axon", "aggregate", "event store");
  }

  @Test
  void givenMissingAggregate_whenHandled_thenReturnsStableApplicationNotFoundResponse() {
    var response = handler.handleAggregateNotFoundException();

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.NOT_FOUND);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo("The requested application was not found")
        .doesNotContain("Axon", "aggregate", "event store");
  }

  @Test
  void givenStaleVersion_whenHandled_thenReturnsConflict() {
    UUID applicationId = UUID.randomUUID();

    var response =
        handler.handleApplicationVersionConflictException(
            new ApplicationVersionConflictException(applicationId, 4L));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo("Application with id " + applicationId + " and version 4 not found");
  }

  @Test
  void givenStaleLinkedGroupVersion_whenHandled_thenReturnsConflict() {
    UUID applicationId = UUID.randomUUID();

    var response =
        handler.handleLinkedApplicationGroupVersionConflictException(
            new LinkedApplicationGroupVersionConflictException(applicationId));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo(
            "Linked group of application "
                + applicationId
                + " does not match the supplied linkedGroupVersion; re-read before retrying");
  }

  @Test
  void givenWorkItemAssignmentConflict_whenHandled_thenReturnsConflict() {
    var response =
        handler.handleWorkItemAssignmentConflictException(
            new WorkItemAssignmentConflictException(UUID.randomUUID(), "it is already assigned"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
  }

  @Test
  void givenConcurrentWriteConflict_whenHandled_thenReturnsRetryableConflictWithoutReporting() {
    var response =
        handler.handleConcurrentWriteConflictException(
            new ConcurrentWriteConflictException(new ConcurrencyException("concurrent write")));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertThat(response.getBody().getDetail())
        .isEqualTo("The resource was changed by a concurrent request; retry the request");
    assertLoggedAtWarnForClientError();
    verifyNoInteractions(errorReporter);
  }

  @Test
  void givenConflictingCreation_whenHandled_thenReturnsStablePublicConflictMessage() {
    UUID applicationId = UUID.randomUUID();

    var response =
        handler.handleApplicationCreationConflictException(
            new ApplicationCreationConflictException(applicationId));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo(
            "Application ID " + applicationId + " already exists with different creation data");
  }

  @Test
  void givenApplicationLinkConflict_whenHandled_thenReturnsConflict() {
    UUID applicationId = UUID.randomUUID();

    var response =
        handler.handleApplicationLinkConflictException(
            new ApplicationLinkConflictException(
                "Application " + applicationId + " already belongs to a different linked group"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo("Application " + applicationId + " already belongs to a different linked group");
  }

  @Test
  void givenIncompatibleAutoGrantOutcome_whenHandled_thenReturnsConflict() {
    UUID applicationId = UUID.randomUUID();

    var response =
        handler.handleApplicationAutoGrantOutcomeConflictException(
            new ApplicationAutoGrantOutcomeConflictException(applicationId));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo(
            "Application " + applicationId + " already has an incompatible auto-grant outcome");
  }

  @Test
  void givenInvalidLifecycleState_whenHandled_thenReturnsUnprocessableEntity() {
    UUID applicationId = UUID.randomUUID();

    var response =
        handler.handleInvalidApplicationStateException(
            new InvalidApplicationStateException(applicationId, "APPLICATION_IN_PROGRESS"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_CONTENT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo(
            "Application "
                + applicationId
                + " cannot be made ready from status APPLICATION_IN_PROGRESS");
  }

  @Test
  void givenConflictingPriorAuthorityCreation_whenHandled_thenReturnsStablePublicConflictMessage() {
    UUID priorAuthorityId = UUID.randomUUID();

    var response =
        handler.handlePriorAuthorityCreationConflictException(
            new PriorAuthorityCreationConflictException(priorAuthorityId));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo("Prior authority submission ID " + priorAuthorityId + " already exists");
  }

  @Test
  void givenPriorAuthorityStatusConflict_whenHandled_thenReturnsConflict() {
    UUID submissionId = UUID.randomUUID();

    var response =
        handler.handlePriorAuthorityStatusConflictException(
            new PriorAuthorityStatusConflictException(submissionId, "DECIDED"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo("Prior authority " + submissionId + " cannot be decided from status DECIDED");
  }

  @Test
  void givenPriorAuthorityVersionConflict_whenHandled_thenReturnsConflict() {
    UUID submissionId = UUID.randomUUID();

    var response =
        handler.handlePriorAuthorityVersionConflictException(
            new PriorAuthorityVersionConflictException(submissionId, 3L));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail())
        .isEqualTo(
            "Prior authority with submission id " + submissionId + " and version 3 not found");
  }

  @Test
  void givenFileConflict_whenHandled_thenReturnsConflict() {
    var response =
        handler.handleFileConflictException(
            new FileConflictException("File already exists in SDS"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.CONFLICT);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail()).isEqualTo("File already exists in SDS");
  }

  @Test
  void givenFileLengthRequired_whenHandled_thenReturnsLengthRequired() {
    var response =
        handler.handleFileLengthRequiredException(
            new FileLengthRequiredException("File content length is required"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.LENGTH_REQUIRED);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail()).isEqualTo("File content length is required");
  }

  @Test
  void givenVirusDetected_whenHandled_thenReturnsBadRequestWithoutReportingToSentry() {
    var response =
        handler.handleVirusDetectedException(
            new VirusDetectedException("Virus detected in uploaded file"));

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertLoggedAtWarnForClientError();
    assertThat(response.getBody().getDetail()).isEqualTo("Virus detected in uploaded file");
    verifyNoInteractions(errorReporter);
  }

  @Test
  void givenVirusScanError_whenHandled_thenReturnsInternalServerErrorAndReportsToSentry() {
    var exception = new VirusScanException("Virus scan gave a non-standard result");
    var response = handler.handleVirusScanException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody().getDetail()).isEqualTo("Virus scan gave a non-standard result");
    verify(errorReporter).report(anyString(), same(exception));
  }

  @Test
  void givenOpaUnavailable_whenHandled_thenReturnsServiceUnavailableAndReports() {
    var exception = new OpaUnavailableException("OPA authorization request failed");
    var response = handler.handleOpaUnavailableException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.SERVICE_UNAVAILABLE);
    assertThat(response.getBody().getDetail()).isEqualTo("Authorization decision unavailable");
    verify(errorReporter).report(anyString(), same(exception));
  }

  @Test
  void givenOauthClientAuthorizationFailure_whenHandled_thenReturnsInternalServerErrorAndReports() {
    var exception =
        new ClientAuthorizationException(
            new OAuth2Error("invalid_client", "invalid credentials", null), "sds-client");
    var response = handler.handleClientAuthorizationException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody().getDetail())
        .isEqualTo("Failed to obtain access token for an external service");
    verify(errorReporter).report(anyString(), same(exception));
  }

  @Test
  void givenUnmappedException_whenHandled_thenReturnsGenericInternalServerErrorAndReports() {
    var exception = new IllegalStateException("something nobody anticipated");
    var response = handler.handleUnexpectedException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody().getDetail()).isEqualTo("An unexpected error occurred");
    assertThat(response.getBody().toString()).doesNotContain("nobody anticipated");
    verify(errorReporter).report(anyString(), same(exception));
  }

  @Test
  void givenJsonDeserializationFailure_whenHandled_thenReturnsBadRequestWithoutReporting() {
    var httpInputMessage = mock(HttpInputMessage.class);
    var exception =
        new HttpMessageNotReadableException("Invalid JSON: unknown enum value", httpInputMessage);
    var response = handler.handleHttpMessageNotReadableException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
    assertThat(response.getBody().getDetail()).isEqualTo("Generic Validation Error");
    verifyNoInteractions(errorReporter);
  }

  @Test
  void givenIntegrityFailure_whenHandled_thenReturnsHttp500WithStableProblemDetail() {
    UUID applicationId = UUID.randomUUID();
    UUID priorAuthorityId = UUID.randomUUID();
    var integrityException =
        new ApplicationHistoryIntegrityException(
            applicationId,
            priorAuthorityId,
            "conflicting priorAuthorityType values: [EXPERT, COUNSEL]");

    var response = handler.handleApplicationHistoryIntegrityException(integrityException);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody().getDetail())
        .isEqualTo("Application history data is inconsistent");
    assertThat(response.getBody().getInstance()).isEqualTo(URI.create("about:blank"));
    assertThat(response.getBody().toString())
        .doesNotContain(applicationId.toString())
        .doesNotContain(priorAuthorityId.toString())
        .doesNotContain("conflicting");
    verify(errorReporter).report(anyString(), same(integrityException));
  }

  @Test
  void givenClientAuthorizationFailure_whenHandled_thenReturnsInternalServerErrorAndReports() {
    var exception =
        new ClientAuthorizationException(
            new OAuth2Error("invalid_token"), "sds-client", "Token request failed");
    var response = handler.handleClientAuthorizationException(exception);

    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.INTERNAL_SERVER_ERROR);
    assertThat(response.getBody().getDetail())
        .isEqualTo("Failed to obtain access token for an external service");
    verify(errorReporter).report(anyString(), same(exception));
  }
}
