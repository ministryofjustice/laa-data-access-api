package uk.gov.justice.laa.dstew.access.command.application.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;

@ExtendWith(MockitoExtension.class)
class UpdateApplicationDraftDocumentTypeV1UseCaseTest {

  private static final Instant OCCURRED_AT = Instant.parse("2026-12-18T16:43:00Z");
  private static final Clock CLOCK = Clock.fixed(OCCURRED_AT, ZoneOffset.UTC);
  private static final AuthenticatedCaller CALLER =
      new AuthenticatedCaller(Optional.empty(), Set.of(), Set.of("1A001B"), Set.of());

  @Mock private RetryingCommandDispatcher dispatcher;

  @Test
  void givenDocumentType_whenExecute_thenDispatchesCommandWithClockTimestamp() {
    when(dispatcher.dispatch(
            any(UpdateApplicationDraftDocumentTypeV1Command.class), eq(String.class)))
        .thenReturn("COURT_ORDER");
    var useCase = new UpdateApplicationDraftDocumentTypeV1UseCase(dispatcher, CLOCK);
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();

    var result = useCase.execute(applicationId, documentId, "COURT_ORDER", CALLER);

    ArgumentCaptor<UpdateApplicationDraftDocumentTypeV1Command> captor =
        ArgumentCaptor.forClass(UpdateApplicationDraftDocumentTypeV1Command.class);
    verify(dispatcher).dispatch(captor.capture(), eq(String.class));
    assertThat(captor.getValue().applicationId()).isEqualTo(applicationId);
    assertThat(captor.getValue().documentId()).isEqualTo(documentId);
    assertThat(captor.getValue().documentType()).isEqualTo("COURT_ORDER");
    assertThat(captor.getValue().occurredAt()).isEqualTo(OCCURRED_AT);
    assertThat(captor.getValue().caller()).isEqualTo(CALLER);
    assertThat(result.documentId()).isEqualTo(documentId);
    assertThat(result.documentType()).isEqualTo("COURT_ORDER");
  }
}
