package uk.gov.justice.laa.dstew.access.command.application.priorauthority.document;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatExceptionOfType;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.same;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.axonframework.messaging.queryhandling.gateway.QueryGateway;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import uk.gov.justice.laa.dstew.access.command.RetryingCommandDispatcher;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.FindPriorAuthorityDraftQuery;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDocumentDeleteCommand;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftSummary;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.service.sds.SdsService;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

@ExtendWith(MockitoExtension.class)
class DeleteEvidenceDocumentUseCaseTest {

  private static final AuthenticatedCaller CALLER =
      new AuthenticatedCaller(Optional.empty(), Set.of(), Set.of("1A001B"), Set.of());
  private static final Clock CLOCK = Clock.fixed(Instant.EPOCH, ZoneOffset.UTC);

  @Mock private SdsService sdsService;
  @Mock private QueryGateway queryGateway;
  @Mock private ErrorReporter errorReporter;
  @Mock private RetryingCommandDispatcher dispatcher;

  private static Stream<Arguments> missingDrafts() {
    return Stream.of(Arguments.of(PriorAuthorityDraftSummary.NONE), Arguments.of((Object) null));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @ValueSource(strings = {"evidence.pdf", "evidence.PDF", "evidence.png", "evidence"})
  void givenDraftExists_whenExecute_thenDispatchesBeforeDeletingTheSdsFile(String filename) {
    final DeletePriorAuthorityDocumentUseCase useCase =
        new DeletePriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, errorReporter, CLOCK);
    UUID priorAuthorityId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    stubDraft(
        priorAuthorityId, documentId, new PriorAuthorityDraftSummary(UUID.randomUUID(), filename));
    when(dispatcher.dispatch(
            any(PriorAuthorityDocumentDeleteCommand.class), eq(DocumentMetadata.class)))
        .thenReturn(pdfDocument(documentId));

    useCase.execute(priorAuthorityId, documentId, CALLER);

    ArgumentCaptor<PriorAuthorityDocumentDeleteCommand> commandCaptor =
        ArgumentCaptor.forClass(PriorAuthorityDocumentDeleteCommand.class);
    InOrder calls = inOrder(dispatcher, sdsService);
    calls.verify(dispatcher).dispatch(commandCaptor.capture(), eq(DocumentMetadata.class));
    calls.verify(sdsService).deleteEvidenceFile(priorAuthorityId, documentId, filename);
    assertThat(commandCaptor.getValue().priorAuthorityId()).isEqualTo(priorAuthorityId);
    assertThat(commandCaptor.getValue().documentId()).isEqualTo(documentId);
    assertThat(commandCaptor.getValue().caller()).isEqualTo(CALLER);
  }

  @Test
  void givenSdsDeletionFails_whenExecute_thenDoesNotPropagateTheFailure() {
    final DeletePriorAuthorityDocumentUseCase useCase =
        new DeletePriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, errorReporter, CLOCK);
    UUID priorAuthorityId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    stubDraft(
        priorAuthorityId,
        documentId,
        new PriorAuthorityDraftSummary(UUID.randomUUID(), "file.PDF"));
    when(dispatcher.dispatch(
            any(PriorAuthorityDocumentDeleteCommand.class), eq(DocumentMetadata.class)))
        .thenReturn(pdfDocument(documentId));
    doThrow(new IllegalStateException("SDS unavailable"))
        .when(sdsService)
        .deleteEvidenceFile(priorAuthorityId, documentId, "file.PDF");

    useCase.execute(priorAuthorityId, documentId, CALLER);

    verify(sdsService).deleteEvidenceFile(priorAuthorityId, documentId, "file.PDF");
  }

  @Test
  void givenSdsDeletionFails_whenExecute_thenReportsToSentry() {
    final DeletePriorAuthorityDocumentUseCase useCase =
        new DeletePriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, errorReporter, CLOCK);
    UUID priorAuthorityId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    stubDraft(
        priorAuthorityId,
        documentId,
        new PriorAuthorityDraftSummary(UUID.randomUUID(), "file.PDF"));
    when(dispatcher.dispatch(
            any(PriorAuthorityDocumentDeleteCommand.class), eq(DocumentMetadata.class)))
        .thenReturn(pdfDocument(documentId));
    IllegalStateException failure = new IllegalStateException("SDS unavailable");
    doThrow(failure).when(sdsService).deleteEvidenceFile(priorAuthorityId, documentId, "file.PDF");

    useCase.execute(priorAuthorityId, documentId, CALLER);

    verify(errorReporter).report(org.mockito.ArgumentMatchers.anyString(), same(failure));
  }

  @ParameterizedTest
  @MethodSource("missingDrafts")
  void givenDraftMissing_whenExecute_thenThrowsNotFoundWithoutDeletingFromSds(
      PriorAuthorityDraftSummary missingDraft) {
    DeletePriorAuthorityDocumentUseCase useCase =
        new DeletePriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, errorReporter, CLOCK);
    UUID priorAuthorityId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    stubDraft(priorAuthorityId, documentId, missingDraft);

    assertThatExceptionOfType(ResourceNotFoundException.class)
        .isThrownBy(() -> useCase.execute(priorAuthorityId, documentId, CALLER));

    verifyNoInteractions(dispatcher, sdsService);
  }

  @Test
  void givenSubmitted_whenExecute_thenRejectsAsNotDraftWithoutDeletingFromSds() {
    DeletePriorAuthorityDocumentUseCase useCase =
        new DeletePriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, errorReporter, CLOCK);
    UUID priorAuthorityId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    stubDraft(priorAuthorityId, documentId, PriorAuthorityDraftSummary.SUBMITTED);

    assertThatExceptionOfType(ValidationException.class)
        .isThrownBy(() -> useCase.execute(priorAuthorityId, documentId, CALLER))
        .satisfies(
            e ->
                assertThat(e.errors())
                    .containsExactly("Documents can only be changed on a prior authority draft"));

    verifyNoInteractions(dispatcher, sdsService);
  }

  @ParameterizedTest
  @ValueSource(strings = {".pdf", ".PDF", ".png", ""})
  void givenSuffixWithoutFilename_whenDeleted_thenUsesAggregateMetadata(String suffix) {
    UUID ownerId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    stubDraft(ownerId, documentId, new PriorAuthorityDraftSummary(UUID.randomUUID(), null));
    when(dispatcher.dispatch(
            any(PriorAuthorityDocumentDeleteCommand.class), eq(DocumentMetadata.class)))
        .thenReturn(pdfDocument(documentId).withFileSuffix(suffix));

    new DeletePriorAuthorityDocumentUseCase(
            queryGateway, dispatcher, sdsService, errorReporter, CLOCK)
        .execute(ownerId, documentId, CALLER);

    verify(sdsService).deleteEvidenceFile(ownerId, documentId, documentId + suffix);
  }

  private DocumentMetadata pdfDocument(UUID documentId) {
    return new DocumentMetadata(
        documentId, null, Instant.EPOCH, 1L, "application/pdf", null, "test", false);
  }

  private void stubDraft(UUID priorAuthorityId, UUID documentId, PriorAuthorityDraftSummary draft) {
    when(queryGateway.query(
            new FindPriorAuthorityDraftQuery(priorAuthorityId, documentId),
            PriorAuthorityDraftSummary.class))
        .thenReturn(CompletableFuture.completedFuture(draft));
  }
}
