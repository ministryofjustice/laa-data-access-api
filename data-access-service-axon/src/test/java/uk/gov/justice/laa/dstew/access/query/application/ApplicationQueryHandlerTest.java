package uk.gov.justice.laa.dstew.access.query.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreatedEvent;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationEvolve;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadRepository;
import uk.gov.justice.laa.dstew.access.query.utils.security.OfficeCodeReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.ReadAccessScope;
import uk.gov.justice.laa.dstew.access.query.utils.security.UnrestrictedReadAccessScope;

class ApplicationQueryHandlerTest {

  private static final UUID APPLICATION_ID = UUID.randomUUID();
  private static final String OFFICE_CODE = "1A001B";
  private static final ReadAccessScope ALL = new UnrestrictedReadAccessScope();

  private final ApplicationReadRepository applicationReadRepository =
      mock(ApplicationReadRepository.class);
  private final LinkedApplicationGroupReadRepository groupReadRepository =
      mock(LinkedApplicationGroupReadRepository.class);
  private final PriorAuthorityReadRepository priorAuthorityReadRepository =
      mock(PriorAuthorityReadRepository.class);
  private final ApplicationQueryHandler handler =
      new ApplicationQueryHandler(
          new ApplicationReadModelAssembler(
              mock(ApplicationDataStore.class),
              applicationReadRepository,
              groupReadRepository,
              mock(ApplicationListIndexReadRepository.class),
              priorAuthorityReadRepository));

  private final ApplicationCreatedEvent created = applicationCreatedEvent(APPLICATION_ID);
  private final Instant startedAt = created.occurredAt().minusSeconds(3600);

  @Test
  void givenSubmittedApplication_whenDetailQueried_thenReturnsContentFromItsEvents() {
    Instant notedAt = created.occurredAt().plusSeconds(60);
    when(applicationReadRepository.findById(APPLICATION_ID)).thenReturn(Optional.empty());

    ApplicationDetailResult detail =
        handler.handle(
            new FindApplicationDetailQuery(APPLICATION_ID, ALL),
            aggregateOf(draftStarted(), created, note(notedAt)));

    ApplicationReadModel application = detail.application();
    assertThat(application.getApplicationId()).isEqualTo(APPLICATION_ID);
    assertThat(application.getStatus()).isEqualTo(created.status());
    assertThat(application.getLaaReference()).isEqualTo("LAA-123");
    assertThat(application.getOfficeCode()).isEqualTo(OFFICE_CODE);
    assertThat(application.getProceedings()).hasSize(1);
    assertThat(application.getCreatedAt()).isEqualTo(startedAt);
    assertThat(application.getSubmittedAt()).isEqualTo(created.occurredAt());
    assertThat(application.getModifiedAt()).isEqualTo(notedAt);
    assertThat(application.getLinkedGroupId()).isNull();
    assertThat(detail.linkedGroup()).isNull();
  }

  @Test
  void givenNanosecondEventTimes_whenDetailQueried_thenRoundsToStoredMicroseconds() {
    Instant submittedAt = Instant.parse("2026-12-07T16:18:53.587809234Z");
    Instant notedAt = Instant.parse("2026-12-07T16:19:53.644537500Z");
    when(applicationReadRepository.findById(APPLICATION_ID)).thenReturn(Optional.empty());

    ApplicationReadModel application =
        handler.handle(
            new FindApplicationByIdQuery(APPLICATION_ID, ALL),
            aggregateOf(occurredAt(created, submittedAt), note(notedAt)));

    assertThat(application.getCreatedAt()).isEqualTo("2026-12-07T16:18:53.587809Z");
    assertThat(application.getSubmittedAt()).isEqualTo("2026-12-07T16:18:53.587809Z");
    assertThat(application.getModifiedAt()).isEqualTo("2026-12-07T16:19:53.644538Z");
  }

  @Test
  void givenProjectedGroupLink_whenDetailQueried_thenTakesLinkAndLaterChangeFromProjection() {
    UUID groupId = UUID.randomUUID();
    UUID leadId = UUID.randomUUID();
    Instant linkedAt = created.occurredAt().plusSeconds(120);
    when(applicationReadRepository.findById(APPLICATION_ID))
        .thenReturn(
            Optional.of(
                ApplicationReadModel.builder()
                    .applicationId(APPLICATION_ID)
                    .linkedGroupId(groupId)
                    .leadApplicationId(leadId)
                    .modifiedAt(linkedAt)
                    .build()));

    ApplicationReadModel application =
        handler.handle(new FindApplicationByIdQuery(APPLICATION_ID, ALL), aggregateOf(created));

    assertThat(application.getLinkedGroupId()).isEqualTo(groupId);
    assertThat(application.getLeadApplicationId()).isEqualTo(leadId);
    assertThat(application.getModifiedAt()).isEqualTo(linkedAt);
  }

  @Test
  void givenUnreadableApplication_whenDetailQueried_thenReturnsNull() {
    ReadAccessScope otherOffice = new OfficeCodeReadAccessScope(Set.of("9Z999Z"));

    assertThat(handler.handle(new FindApplicationDetailQuery(APPLICATION_ID, ALL), null)).isNull();
    assertThat(handler.handle(new FindApplicationDetailQuery(APPLICATION_ID, ALL), aggregateOf()))
        .isNull();
    assertThat(
            handler.handle(
                new FindApplicationDetailQuery(APPLICATION_ID, ALL), aggregateOf(draftStarted())))
        .isNull();
    assertThat(
            handler.handle(
                new FindApplicationDetailQuery(APPLICATION_ID, ALL),
                aggregateOf(withoutContent(created))))
        .isNull();
    assertThat(
            handler.handle(
                new FindApplicationDetailQuery(APPLICATION_ID, otherOffice), aggregateOf(created)))
        .isNull();
    assertThat(
            handler.handle(
                new FindApplicationByIdQuery(APPLICATION_ID, otherOffice), aggregateOf(created)))
        .isNull();
  }

  @Test
  void givenNotes_whenQueried_thenReturnsSubmittedNotesAndEmptyForDraft() {
    Instant notedAt = created.occurredAt().plusSeconds(60);

    assertThat(
            handler
                .handle(
                    new FindNotesForApplicationQuery(APPLICATION_ID, ALL),
                    aggregateOf(created, note(notedAt)))
                .notes())
        .singleElement()
        .satisfies(note -> assertThat(note.noteText()).isEqualTo("note"));
    assertThat(
            handler
                .handle(
                    new FindNotesForApplicationQuery(APPLICATION_ID, ALL),
                    aggregateOf(draftStarted()))
                .notes())
        .isEmpty();
    assertThat(handler.handle(new FindNotesForApplicationQuery(APPLICATION_ID, ALL), null))
        .isNull();
    assertThat(
            handler.handle(
                new FindNotesForApplicationQuery(
                    APPLICATION_ID, new OfficeCodeReadAccessScope(Set.of("9Z999Z"))),
                aggregateOf(created)))
        .isNull();
  }

  @Test
  void givenDraftDocument_whenQueriedBeforeAndAfterSubmission_thenReturnsItsFilename() {
    UUID documentId = UUID.randomUUID();
    ApplicationDocumentUploadedEvent uploaded = uploaded(documentId, "evidence.pdf");
    FindApplicationDocumentQuery query =
        new FindApplicationDocumentQuery(APPLICATION_ID, documentId, true, Set.of(OFFICE_CODE));

    EvidenceDocument draftDocument = handler.handle(query, aggregateOf(draftStarted(), uploaded));
    EvidenceDocument submittedDocument =
        handler.handle(query, aggregateOf(draftStarted(), uploaded, created));

    assertThat(draftDocument.fileName()).isEqualTo("evidence.pdf");
    assertThat(draftDocument.documentType()).isEqualTo("GATEWAY_EVIDENCE");
    assertThat(submittedDocument.fileName()).isEqualTo("evidence.pdf");
  }

  @Test
  void givenUnknownDocumentOrApplication_whenDocumentQueried_thenReturnsNull() {
    FindApplicationDocumentQuery query =
        new FindApplicationDocumentQuery(
            APPLICATION_ID, UUID.randomUUID(), true, Set.of(OFFICE_CODE));

    assertThat(handler.handle(query, null)).isNull();
    assertThat(handler.handle(query, aggregateOf())).isNull();
    assertThat(
            handler.handle(
                query, aggregateOf(draftStarted(), uploaded(UUID.randomUUID(), "other.pdf"))))
        .isNull();
  }

  @Test
  void givenDeletedDocument_whenDocumentQueried_thenReturnsNull() {
    UUID documentId = UUID.randomUUID();
    ApplicationAggregate aggregate =
        aggregateOf(draftStarted(), uploaded(documentId, "evidence.pdf"));
    List<DocumentMetadata> documents = aggregate.getState().getUploadedDocuments();
    documents.set(0, documents.getFirst().withDeleted(true));

    assertThat(
            handler.handle(
                new FindApplicationDocumentQuery(
                    APPLICATION_ID, documentId, true, Set.of(OFFICE_CODE)),
                aggregate))
        .isNull();
  }

  private ApplicationDraftStartedEvent draftStarted() {
    return new ApplicationDraftStartedEvent(
        APPLICATION_ID,
        1,
        "fingerprint",
        startedAt,
        OFFICE_CODE,
        "APPLICATION_IN_PROGRESS",
        "LAA-123",
        Map.of(),
        List.of());
  }

  private ApplicationDocumentUploadedEvent uploaded(UUID documentId, String filename) {
    return new ApplicationDocumentUploadedEvent(
        APPLICATION_ID,
        documentId,
        "GATEWAY_EVIDENCE",
        startedAt.plusSeconds(60),
        12L,
        "application/pdf",
        "checksum",
        "CIVIL_APPLY",
        null,
        "pdf",
        filename);
  }

  private static NoteCreatedEvent note(Instant at) {
    return new NoteCreatedEvent(APPLICATION_ID, 1L, at, "note");
  }

  private static ApplicationCreatedEvent occurredAt(ApplicationCreatedEvent event, Instant at) {
    return new ApplicationCreatedEvent(
        event.applicationId(),
        event.applicationDataVersion(),
        event.requestFingerprint(),
        event.status(),
        event.schemaVersion(),
        at,
        event.potentialDuplicates(),
        event.officeCode(),
        event.laaReference(),
        event.proceedingIds(),
        event.content());
  }

  private static ApplicationCreatedEvent withoutContent(ApplicationCreatedEvent event) {
    return new ApplicationCreatedEvent(
        event.applicationId(),
        event.applicationDataVersion(),
        event.requestFingerprint(),
        event.status(),
        event.schemaVersion(),
        event.occurredAt(),
        event.potentialDuplicates(),
        event.officeCode(),
        event.laaReference(),
        event.proceedingIds(),
        null);
  }

  private static ApplicationAggregate aggregateOf(Object... events) {
    ApplicationState state = new ApplicationState();
    for (Object event : events) {
      switch (event) {
        case ApplicationDraftStartedEvent e -> ApplicationEvolve.apply(state, e);
        case ApplicationCreatedEvent e -> ApplicationEvolve.apply(state, e);
        case ApplicationDocumentUploadedEvent e -> ApplicationEvolve.apply(state, e);
        case NoteCreatedEvent e -> ApplicationEvolve.apply(state, e);
        default -> throw new IllegalArgumentException(event.toString());
      }
    }
    ApplicationAggregate aggregate = mock(ApplicationAggregate.class);
    when(aggregate.getState()).thenReturn(state);
    when(aggregate.getApplicationId()).thenReturn(state.getApplicationId());
    return aggregate;
  }
}
