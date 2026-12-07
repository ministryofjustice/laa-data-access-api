package uk.gov.justice.laa.dstew.access.command.application.handler;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetailsFactory;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentTypeUpdateCommand;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.command.application.draft.UpdateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.validation.JsonSchemaValidator;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

class ApplicationDraftV1CommandHandlersTest {
  private static final UUID ID = UUID.fromString("123e4567-e89b-12d3-a456-426614174000");
  private static final Instant NOW = Instant.parse("2026-11-18T10:00:00Z");
  private static final Map<String, Object> CONTENT = Map.of("name", "private");

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = " ")
  void createRejectsMissingOfficeCodeBeforeAuthorisation(String officeCode) {
    var policy = mock(OfficeCodeWriteAccessPolicy.class);
    var events = mock(EventAppender.class);
    var command =
        new CreateApplicationDraftV1Command(
            ID, officeCode, null, null, CONTENT, "{}", 1, NOW, List.of(), Map.of(), null);

    assertThatThrownBy(
            () ->
                new CreateApplicationDraftV1CommandHandler().handle(command, null, policy, events))
        .isInstanceOfSatisfying(
            ValidationException.class,
            exception -> assertThat(exception.errors()).containsExactly("officeCode is required"));
    verifyNoInteractions(policy, events);
  }

  @Test
  void documentTypeUpdateRejectsInvalidTypeWithoutEmittingEvent() {
    UUID documentId = UUID.randomUUID();
    var state = mock(ApplicationState.class);
    var aggregate = draft(state);
    when(state.draftApplicationContent()).thenReturn(Optional.of(CONTENT));
    when(state.getUploadedDocuments())
        .thenReturn(
            List.of(new DocumentMetadata(documentId, null, NOW, 1L, null, null, null, false)));
    var events = mock(EventAppender.class);
    var command = new ApplicationDocumentTypeUpdateCommand(ID, documentId, "INVALID", NOW, null);

    assertThatThrownBy(
            () ->
                new ApplicationDocumentTypeUpdateCommandHandler()
                    .handle(command, aggregate, mock(OfficeCodeWriteAccessPolicy.class), events))
        .isInstanceOfSatisfying(
            ValidationException.class,
            exception ->
                assertThat(exception.errors())
                    .containsExactly("A valid document type is required"));
    verifyNoInteractions(events);
  }

  @ParameterizedTest
  @CsvSource({"false, 0", "true, null", "true, 1"})
  void updateRejectsLegacyMissingAndStaleVersions(boolean versioned, String requestedVersion) {
    var state = mock(ApplicationState.class);
    var aggregate = draft(state);
    var events = mock(EventAppender.class);
    when(state.isVersionedDraft()).thenReturn(versioned);
    when(state.draftApplicationContent()).thenReturn(Optional.of(CONTENT));
    var command =
        new UpdateApplicationDraftCommand(
            ID,
            null,
            CONTENT,
            "{}",
            NOW,
            List.of(),
            Map.of(),
            "null".equals(requestedVersion) ? null : Long.valueOf(requestedVersion),
            null);

    assertThatThrownBy(
            () ->
                new UpdateApplicationDraftCommandHandler()
                    .handle(command, aggregate, mock(OfficeCodeWriteAccessPolicy.class), events))
        .isInstanceOf(ApplicationVersionConflictException.class);
    verifyNoInteractions(events);
  }

  @ParameterizedTest
  @CsvSource({"false, 0", "true, null", "true, 1"})
  void submitRejectsLegacyMissingAndStaleVersions(boolean versioned, String requestedVersion) {
    var state = mock(ApplicationState.class);
    var aggregate = draft(state);
    when(state.isVersionedDraft()).thenReturn(versioned);
    var events = mock(EventAppender.class);
    var factory = mock(ApplicationCreationDetailsFactory.class);
    var validator = mock(JsonSchemaValidator.class);
    var policy = mock(OfficeCodeWriteAccessPolicy.class);
    var store = mock(ApplicationDataStore.class);
    var command =
        new SubmitApplicationDraftV1Command(
            ID, NOW, "null".equals(requestedVersion) ? null : Long.valueOf(requestedVersion), null);

    assertThatThrownBy(
            () ->
                new SubmitApplicationDraftV1CommandHandler()
                    .handle(command, aggregate, factory, validator, policy, store, events))
        .isInstanceOf(ApplicationVersionConflictException.class);
    verifyNoInteractions(factory, validator, store, events);
  }

  @ParameterizedTest
  @CsvSource({"null, 'laaReference is required'", "' ', 'laaReference is required'"})
  void submitRejectsMissingLaaReference(String reference, String expected) {
    var state = mock(ApplicationState.class);
    var aggregate = draft(state);
    when(state.isVersionedDraft()).thenReturn(true);
    when(state.draftApplicationContent()).thenReturn(Optional.of(CONTENT));
    when(state.getLaaReference()).thenReturn("null".equals(reference) ? null : reference);
    var events = mock(EventAppender.class);
    var factory = mock(ApplicationCreationDetailsFactory.class);
    var validator = mock(JsonSchemaValidator.class);
    var policy = mock(OfficeCodeWriteAccessPolicy.class);
    var store = mock(ApplicationDataStore.class);
    var command = new SubmitApplicationDraftV1Command(ID, NOW, 0L, null);

    assertThatThrownBy(
            () ->
                new SubmitApplicationDraftV1CommandHandler()
                    .handle(command, aggregate, factory, validator, policy, store, events))
        .isInstanceOfSatisfying(
            ValidationException.class,
            exception -> assertThat(exception.errors()).containsExactly(expected.split("\\|")));
    verify(validator).validate(CONTENT, "BaseCivilApplication.json", 0);
    verifyNoInteractions(factory, store, events);
  }

  private static ApplicationAggregate draft(ApplicationState state) {
    var aggregate = mock(ApplicationAggregate.class);
    when(aggregate.getState()).thenReturn(state);
    when(aggregate.getApplicationId()).thenReturn(ID);
    return aggregate;
  }
}
