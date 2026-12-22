package uk.gov.justice.laa.dstew.access.command.application.draft;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.service.sds.SdsDeleteResult;
import uk.gov.justice.laa.dstew.access.service.sds.SdsDeleteResult.DocumentDeletion;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;

@ExtendWith(MockitoExtension.class)
class DeleteApplicationDraftDocumentV1UseCaseTest {

  private static final Instant OCCURRED_AT = Instant.parse("2026-12-18T16:43:00Z");
  private static final Clock CLOCK = Clock.fixed(OCCURRED_AT, ZoneOffset.UTC);
  private static final AuthenticatedCaller CALLER =
      new AuthenticatedCaller(Optional.empty(), Set.of(), Set.of("1A001B"), Set.of());
  private static final UUID DOCUMENT_ID = UUID.fromString("00000000-0000-0000-0000-000000000002");

  @Mock private RetryingCommandDispatcher dispatcher;
  @Mock private SdsService sdsService;
  @Mock private ErrorReporter errorReporter;

  private DeleteApplicationDraftDocumentV1UseCase useCase() {
    return new DeleteApplicationDraftDocumentV1UseCase(
        dispatcher, sdsService, errorReporter, CLOCK);
  }

  private static EvidenceDocument evidence(UUID documentId, String fileSuffix) {
    return new EvidenceDocument(
        documentId,
        "GATEWAY_EVIDENCE",
        "evidence.pdf",
        "pdf",
        "application/pdf",
        12L,
        OCCURRED_AT,
        "CIVIL_APPLY",
        "checksum",
        fileSuffix);
  }

  private static Stream<SdsDeleteResult> unconfirmedResults() {
    String fileId = DOCUMENT_ID + ".pdf";
    return Stream.of(
        null,
        new SdsDeleteResult(null),
        new SdsDeleteResult(List.of()),
        new SdsDeleteResult(
            List.of(new DocumentDeletion(fileId, 204), new DocumentDeletion("other.pdf", 204))),
        new SdsDeleteResult(Collections.singletonList(null)),
        new SdsDeleteResult(List.of(new DocumentDeletion("different-id.pdf", 204))),
        new SdsDeleteResult(List.of(new DocumentDeletion(fileId, null))),
        new SdsDeleteResult(List.of(new DocumentDeletion(fileId, 500))));
  }

  @Test
  void givenAlreadyDeletedDocument_whenExecute_thenSkipsSdsAndErrorReporting() {
    UUID applicationId = UUID.randomUUID();
    when(dispatcher.dispatch(
            any(DeleteApplicationDraftDocumentV1Command.class), eq(EvidenceDocument.class)))
        .thenReturn(null);

    useCase().execute(applicationId, DOCUMENT_ID, CALLER);

    verifyNoInteractions(sdsService, errorReporter);
  }

  @ParameterizedTest
  @ValueSource(ints = {200, 204, 404})
  void givenConfirmedSdsStatus_whenExecute_thenCommitsBeforeDeletingWithoutReporting(int status) {
    UUID applicationId = UUID.randomUUID();
    EvidenceDocument doc = evidence(DOCUMENT_ID, ".pdf");
    when(dispatcher.dispatch(
            any(DeleteApplicationDraftDocumentV1Command.class), eq(EvidenceDocument.class)))
        .thenReturn(doc);
    when(sdsService.deleteEvidenceFile(applicationId, DOCUMENT_ID, DOCUMENT_ID + ".pdf"))
        .thenReturn(
            new SdsDeleteResult(List.of(new DocumentDeletion(DOCUMENT_ID + ".pdf", status))));

    useCase().execute(applicationId, DOCUMENT_ID, CALLER);

    ArgumentCaptor<DeleteApplicationDraftDocumentV1Command> commandCaptor =
        ArgumentCaptor.forClass(DeleteApplicationDraftDocumentV1Command.class);
    InOrder order = inOrder(dispatcher, sdsService);
    order.verify(dispatcher).dispatch(commandCaptor.capture(), eq(EvidenceDocument.class));
    order.verify(sdsService).deleteEvidenceFile(applicationId, DOCUMENT_ID, DOCUMENT_ID + ".pdf");
    assertThat(commandCaptor.getValue().applicationId()).isEqualTo(applicationId);
    assertThat(commandCaptor.getValue().documentId()).isEqualTo(DOCUMENT_ID);
    assertThat(commandCaptor.getValue().occurredAt()).isEqualTo(OCCURRED_AT);
    assertThat(commandCaptor.getValue().caller()).isEqualTo(CALLER);
    verifyNoInteractions(errorReporter);
  }

  @ParameterizedTest
  @MethodSource("unconfirmedResults")
  void givenUnconfirmedSdsResult_whenExecute_thenReportsFailureWithoutThrowing(
      SdsDeleteResult result) {
    UUID applicationId = UUID.randomUUID();
    when(dispatcher.dispatch(
            any(DeleteApplicationDraftDocumentV1Command.class), eq(EvidenceDocument.class)))
        .thenReturn(evidence(DOCUMENT_ID, ".pdf"));
    when(sdsService.deleteEvidenceFile(applicationId, DOCUMENT_ID, DOCUMENT_ID + ".pdf"))
        .thenReturn(result);

    useCase().execute(applicationId, DOCUMENT_ID, CALLER);

    ArgumentCaptor<Throwable> throwableCaptor = ArgumentCaptor.forClass(Throwable.class);
    verify(errorReporter)
        .report(
            eq(
                "Application draft document cleanup failed for applicationId=%s documentId=%s"
                    .formatted(applicationId, DOCUMENT_ID)),
            throwableCaptor.capture());
    assertThat(throwableCaptor.getValue())
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("SDS did not confirm document cleanup");
  }

  @Test
  void givenSdsThrowsException_whenExecute_thenReportsSanitizedFailureWithoutThrowing() {
    UUID applicationId = UUID.randomUUID();
    when(dispatcher.dispatch(
            any(DeleteApplicationDraftDocumentV1Command.class), eq(EvidenceDocument.class)))
        .thenReturn(evidence(DOCUMENT_ID, ".pdf"));
    doThrow(new IllegalArgumentException("secret-storage-key"))
        .when(sdsService)
        .deleteEvidenceFile(applicationId, DOCUMENT_ID, DOCUMENT_ID + ".pdf");

    useCase().execute(applicationId, DOCUMENT_ID, CALLER);

    ArgumentCaptor<Throwable> throwableCaptor = ArgumentCaptor.forClass(Throwable.class);
    verify(errorReporter)
        .report(
            eq(
                "Application draft document cleanup failed for applicationId=%s documentId=%s"
                    .formatted(applicationId, DOCUMENT_ID)),
            throwableCaptor.capture());
    assertThat(throwableCaptor.getValue())
        .isInstanceOf(IllegalStateException.class)
        .hasMessage("SDS document cleanup failed: IllegalArgumentException");
  }
}
