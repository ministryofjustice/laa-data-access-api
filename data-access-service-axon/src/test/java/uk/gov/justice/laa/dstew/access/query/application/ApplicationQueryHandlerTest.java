package uk.gov.justice.laa.dstew.access.query.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreatedEvent;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.modelling.StateManager;
import org.junit.jupiter.api.Test;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationAggregate;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationEvolve;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationState;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataStore;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupAggregate;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupEvolve;
import uk.gov.justice.laa.dstew.access.command.application.linkedgroup.LinkedApplicationGroupState;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.PriorAuthorityDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.content.priorauthority.EvidenceDocument;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadModel;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.priorauthority.PriorAuthorityReadRepository;
import uk.gov.justice.laa.dstew.access.query.lifecycle.LifecycleStreamReader;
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
  private final ApplicationListIndexReadRepository listIndexRepository =
      mock(ApplicationListIndexReadRepository.class);
  private final LifecycleStreamReader lifecycleStreamReader = mock(LifecycleStreamReader.class);
  private final StateManager stateManager = mock(StateManager.class);
  private final ApplicationQueryHandler handler =
      new ApplicationQueryHandler(
          new ApplicationReadModelAssembler(
              mock(ApplicationDataStore.class),
              applicationReadRepository,
              groupReadRepository,
              listIndexRepository,
              priorAuthorityReadRepository),
          lifecycleStreamReader);

  private final ApplicationCreatedEvent created = applicationCreatedEvent(APPLICATION_ID);
  private final Instant startedAt = created.occurredAt().minusSeconds(3600);

  @Test
  void givenSubmittedApplication_whenDetailQueried_thenReturnsContentFromItsEvents() {
    Instant notedAt = created.occurredAt().plusSeconds(60);
    when(applicationReadRepository.findById(APPLICATION_ID)).thenReturn(Optional.empty());

    ApplicationDetailResult detail =
        handler.handle(
            new FindApplicationDetailQuery(APPLICATION_ID, ALL),
            aggregateOf(draftStarted(), created, note(notedAt)),
            stateManager,
            null);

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
  void
      givenRelationsInLifecycleStream_whenDetailQueried_thenTakesThemFromStreamAndGroupAggregate() {
    UUID priorAuthorityId = UUID.randomUUID();
    UUID groupId = UUID.randomUUID();
    UUID leadId = UUID.randomUUID();
    var groupCreated =
        new LinkedApplicationGroupCreatedEvent(
            groupId, leadId, List.of(leadId, APPLICATION_ID), created.occurredAt());
    when(applicationReadRepository.findById(APPLICATION_ID)).thenReturn(Optional.empty());
    when(lifecycleStreamReader.read(APPLICATION_ID))
        .thenReturn(
            List.of(
                message(
                    new PriorAuthorityDraftStartedEvent(
                        priorAuthorityId, APPLICATION_ID, "EXPERT", 1, created.occurredAt())),
                message(groupCreated)));
    var group = mock(LinkedApplicationGroupAggregate.class);
    var groupState = new LinkedApplicationGroupState();
    LinkedApplicationGroupEvolve.apply(groupState, groupCreated);
    when(group.getState()).thenReturn(groupState);
    when(stateManager.loadEntity(LinkedApplicationGroupAggregate.class, groupId, null))
        .thenReturn(CompletableFuture.completedFuture(group));
    when(listIndexRepository.findAllById(List.of(leadId, APPLICATION_ID)))
        .thenReturn(List.of(member(leadId), member(APPLICATION_ID)));

    ApplicationDetailResult detail =
        handler.handle(
            new FindApplicationDetailQuery(APPLICATION_ID, ALL),
            aggregateOf(created),
            stateManager,
            null);

    assertThat(detail.priorAuthorities())
        .singleElement()
        .satisfies(
            priorAuthority -> {
              assertThat(priorAuthority.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
              assertThat(priorAuthority.getStatus()).isEqualTo("DRAFT");
            });
    assertThat(detail.linkedGroup().getGroupId()).isEqualTo(groupId);
    assertThat(detail.application().getLinkedGroupId()).isEqualTo(groupId);
    assertThat(detail.application().getLeadApplicationId()).isEqualTo(leadId);
    verifyNoInteractions(priorAuthorityReadRepository, groupReadRepository);
  }

  private static EventMessage message(Object payload) {
    return new GenericEventMessage(new MessageType(payload.getClass()), payload);
  }

  private static ApplicationListIndexReadModel member(UUID applicationId) {
    return ApplicationListIndexReadModel.builder()
        .applicationId(applicationId)
        .laaReference("LAA-" + applicationId)
        .status("APPLICATION_SUBMITTED")
        .clientFirstName("Ada")
        .clientLastName("Lovelace")
        .build();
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

    assertThat(
            handler.handle(
                new FindApplicationDetailQuery(APPLICATION_ID, ALL), null, stateManager, null))
        .isNull();
    assertThat(
            handler.handle(
                new FindApplicationDetailQuery(APPLICATION_ID, ALL),
                aggregateOf(draftStarted()),
                stateManager,
                null))
        .isNull();
    assertThat(
            handler.handle(
                new FindApplicationDetailQuery(APPLICATION_ID, ALL),
                aggregateOf(withoutContent(created)),
                stateManager,
                null))
        .isNull();
    assertThat(
            handler.handle(
                new FindApplicationDetailQuery(APPLICATION_ID, otherOffice),
                aggregateOf(created),
                stateManager,
                null))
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
        new FindApplicationDocumentQuery(APPLICATION_ID, documentId);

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
        new FindApplicationDocumentQuery(APPLICATION_ID, UUID.randomUUID());

    assertThat(handler.handle(query, null)).isNull();
    assertThat(
            handler.handle(
                query, aggregateOf(draftStarted(), uploaded(UUID.randomUUID(), "other.pdf"))))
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
