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
import java.util.Set;
import java.util.UUID;
import org.axonframework.messaging.eventhandling.gateway.EventAppender;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.ArgumentMatchers;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetailsFactory;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.CreateApplicationDraftV1Command;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.OfficeCodeWriteAccessPolicy;
import uk.gov.justice.laa.dstew.access.validation.JsonSchemaValidator;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

@ExtendWith(MockitoExtension.class)
class CreateApplicationDraftCommandHandlerTest {
  private static final String ACCESS_AS_PROVIDER = "access_as_provider";
  @Mock private ApplicationCreationDetailsFactory factory;
  @Mock private JsonSchemaValidator jsonSchemaValidator;
  @Mock private EventAppender eventAppender;

  @Test
  void v1CreateUsesInjectedEmptyAggregate() {
    UUID applicationId = UUID.randomUUID();
    var aggregate = mock(ApplicationAggregate.class);
    when(aggregate.getState()).thenReturn(new ApplicationState());

    assertThat(
            new CreateApplicationDraftV1CommandHandler()
                .handle(
                    v1Command(applicationId, "1A001B"),
                    aggregate,
                    new OfficeCodeWriteAccessPolicy(),
                    eventAppender))
        .isZero();
    verify(eventAppender).append(ArgumentMatchers.isA(ApplicationDraftCreatedEvent.class));
  }

  @Test
  void v1CreateStartsDraftWhenNoAggregateIsInjected() {
    UUID applicationId = UUID.randomUUID();

    assertThat(
            new CreateApplicationDraftV1CommandHandler()
                .handle(
                    v1Command(applicationId, "1A001B"),
                    null,
                    new OfficeCodeWriteAccessPolicy(),
                    eventAppender))
        .isZero();
    verify(eventAppender).append(ArgumentMatchers.isA(ApplicationDraftCreatedEvent.class));
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = " ")
  void v1CreateRejectsMissingOfficeCode(String officeCode) {
    var accessPolicy = mock(OfficeCodeWriteAccessPolicy.class);

    assertThatThrownBy(
            () ->
                new CreateApplicationDraftV1CommandHandler()
                    .handle(
                        v1Command(UUID.randomUUID(), officeCode),
                        null,
                        accessPolicy,
                        eventAppender))
        .isInstanceOfSatisfying(
            ValidationException.class,
            exception -> assertThat(exception.errors()).containsExactly("officeCode is required"));
    verifyNoInteractions(accessPolicy, eventAppender);
  }

  private static CreateApplicationDraftV1Command v1Command(UUID applicationId, String officeCode) {
    return new CreateApplicationDraftV1Command(
        applicationId,
        officeCode,
        null,
        Map.of(),
        "{}",
        1,
        Instant.EPOCH,
        List.of(),
        Map.of(),
        new AuthenticatedCaller(
            Optional.empty(), Set.of(ACCESS_AS_PROVIDER), Set.of("1A001B"), Set.of()));
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenNoApplicationYet_whenHandled_thenStartsDraftWithItsContent(boolean entityInjected) {
    UUID applicationId = UUID.randomUUID();
    Map<String, Object> content = Map.of("provider", Map.of("officeCode", "1A001B"));
    CreateApplicationDraftCommand command =
        new CreateApplicationDraftCommand(
            applicationId,
            "APPLICATION_SUBMITTED",
            "LAA-123",
            content,
            "{\"request\":true}",
            1,
            "schema",
            Instant.parse("2026-11-18T10:00:00Z"),
            List.of());
    ApplicationAggregate application = null;
    if (entityInjected) {
      application = mock(ApplicationAggregate.class);
      when(application.getApplicationId()).thenReturn(null);
    }

    UUID result =
        new CreateApplicationDraftCommandHandler()
            .handle(command, application, factory, jsonSchemaValidator, eventAppender);

    assertThat(result).isEqualTo(applicationId);
    verify(factory).validate(content);
    ArgumentCaptor<Object> appended = ArgumentCaptor.forClass(Object.class);
    verify(eventAppender).append(appended.capture());
    assertThat(appended.getValue())
        .isInstanceOfSatisfying(
            ApplicationDraftStartedEvent.class,
            event -> {
              assertThat(event.applicationId()).isEqualTo(applicationId);
              assertThat(event.laaReference()).isEqualTo("LAA-123");
              assertThat(event.officeCode()).isEqualTo("1A001B");
            });
  }
}
