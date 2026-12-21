package uk.gov.justice.laa.dstew.access.command.application;

import static org.assertj.core.api.Assertions.assertThat;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreatedEventFixture.applicationCreationDetails;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationMeritsDecision;
import uk.gov.justice.laa.dstew.access.command.application.decision.ApplicationDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftReplacedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ready.ApplicationReadyForManualAssessmentEvent;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdatedEvent;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;

/** Unit tests for {@link ApplicationEvolve} decision-fold behaviour. */
class ApplicationEvolveTest {

  @Test
  void replacingDraftUpdatesModificationTimeAndPreservesCreationTime() {
    UUID id = UUID.randomUUID();
    Instant createdAt = Instant.parse("2026-01-01T10:00:00Z");
    Instant modifiedAt = createdAt.plusSeconds(60);
    ApplicationState state = new ApplicationState();
    ApplicationEvolve.apply(
        state,
        new ApplicationDraftCreatedEvent(
            id, 1, null, createdAt, "1A001B", null, Map.of(), null, Map.of()));

    ApplicationEvolve.apply(
        state,
        new ApplicationDraftReplacedEvent(
            id, modifiedAt, 1L, "1A001B", "LAA-1", Map.of(), null, null));

    assertThat(state.getCreatedAt()).isEqualTo(createdAt);
    assertThat(state.getModifiedAt()).isEqualTo(modifiedAt);
    assertThat(state.getApplicationVersion()).isEqualTo(1L);
  }

  @Test
  void submittedVersionedDraftRetainsItsOriginalOwnerOnReplay() {
    UUID id = UUID.randomUUID();
    ApplicationState state = new ApplicationState();
    Map<String, Object> stash = Map.of("errors", "required");
    ApplicationEvolve.apply(
        state,
        new ApplicationDraftCreatedEvent(
            id, 1, null, Instant.EPOCH, "1A001B", null, Map.of(), null, stash));
    assertThat(state.versionedDraft).isTrue();
    assertThat(state.draftStash).isEqualTo(stash);

    ApplicationEvolve.apply(
        state,
        new ApplicationCreatedEvent(
            id, 0, null, "APPLICATION_SUBMITTED", 1, Instant.EPOCH, null, "3C003D", "LAA-1"));

    assertThat(state.getOfficeCode()).isEqualTo("1A001B");
  }

  @Test
  void legacyDraftStartedEventDoesNotSetVersionedDraftState() {
    ApplicationState state = new ApplicationState();

    ApplicationEvolve.apply(
        state,
        new ApplicationDraftStartedEvent(
            UUID.randomUUID(), 1, null, Instant.EPOCH, "1A001B", null, null, Map.of(), null));

    assertThat(state.versionedDraft).isFalse();
    assertThat(state.draftStash).isNull();
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(longs = 3L)
  void givenDocumentUploadVersion_whenApplied_thenAdvancesOnlyReferencedDataVersion(Long version) {
    ApplicationState state = new ApplicationState();
    state.applicationDataVersion = 2L;
    state.applicationVersion = 7L;
    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            UUID.randomUUID(),
            UUID.randomUUID(),
            "INVOICE",
            Instant.now(),
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            version));

    assertThat(state.applicationDataVersion).isEqualTo(version == null ? 2L : version);
    assertThat(state.applicationVersion).isEqualTo(7L);
    assertThat(state.uploadedDocuments.getFirst().deleted()).isFalse();
  }

  @Test
  void givenLegacySerializedUpload_whenDeserialized_thenPreservesDataVersion() throws Exception {
    String json =
        """
        {"applicationId":"00000000-0000-0000-0000-000000000001",
         "documentId":"00000000-0000-0000-0000-000000000002",
         "documentType":"INVOICE","uploadedAt":"2026-09-28T10:00:00Z",
         "size":12,"contentType":"application/pdf","checksum":"checksum",
         "sourceService":"CIVIL_APPLY"}
        """;
    ApplicationDocumentUploadedEvent event =
        new ObjectMapper()
            .findAndRegisterModules()
            .readValue(json, ApplicationDocumentUploadedEvent.class);
    ApplicationState state = new ApplicationState();
    state.applicationDataVersion = 2L;

    ApplicationEvolve.apply(state, event);

    assertThat(event.applicationDataVersion()).isNull();
    assertThat(state.applicationDataVersion).isEqualTo(2L);
    assertThat(state.uploadedDocuments).hasSize(1);
    assertThat(state.uploadedDocuments.getFirst().documentType()).isEqualTo("INVOICE");
  }

  @ParameterizedTest
  @ValueSource(booleans = {true, false})
  void givenHistoricalMetadataJson_whenReadAsSharedRecord_thenPreservesStoredShape(
      boolean deleted) {
    String json =
        """
        {"documentId":"00000000-0000-0000-0000-000000000002",
         "documentType":"INVOICE","uploadedAt":"2026-09-28T10:00:00Z",
         "size":12,"contentType":"application/pdf","checksum":"checksum",
         "sourceService":"CIVIL_APPLY","deleted":%s}
        """
            .formatted(deleted);
    var objectMapper = tools.jackson.databind.json.JsonMapper.builder().build();

    DocumentMetadata document = objectMapper.readValue(json, DocumentMetadata.class);

    assertThat(document.documentType()).isEqualTo("INVOICE");
    assertThat(document.deleted()).isEqualTo(deleted);
    assertThat(objectMapper.readTree(objectMapper.writeValueAsString(document)))
        .isEqualTo(objectMapper.readTree(json));
  }

  @ParameterizedTest
  @ValueSource(strings = {"", ".pdf", ".PDF"})
  void givenMetadataWithKnownSuffix_whenSerialized_thenPreservesSuffix(String fileSuffix) {
    DocumentMetadata document =
        new DocumentMetadata(
            UUID.randomUUID(),
            "INVOICE",
            Instant.parse("2026-09-28T10:00:00Z"),
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            false,
            fileSuffix);
    var objectMapper = tools.jackson.databind.json.JsonMapper.builder().build();

    String json = objectMapper.writeValueAsString(document);

    assertThat(objectMapper.readTree(json).get("fileSuffix").asText()).isEqualTo(fileSuffix);
    assertThat(objectMapper.readValue(json, DocumentMetadata.class)).isEqualTo(document);
  }

  @Test
  void givenDecisionMadeEventWithGranted_whenApply_thenSetsOverallDecision() {
    ApplicationState state = new ApplicationState();
    UUID applicationId = UUID.randomUUID();
    state.applicationId = applicationId;
    ApplicationDecisionMadeEvent event =
        new ApplicationDecisionMadeEvent(
            applicationId, 1L, 1L, "GRANTED", AutoGrantedState.AUTOGRANTED, Instant.now());

    ApplicationEvolve.apply(state, event);

    assertThat(state.overallDecision).isEqualTo("GRANTED");
  }

  @Test
  void givenDecisionMadeEventWithRefused_whenApply_thenSetsOverallDecision() {
    ApplicationState state = new ApplicationState();
    UUID applicationId = UUID.randomUUID();
    state.applicationId = applicationId;
    ApplicationDecisionMadeEvent event =
        new ApplicationDecisionMadeEvent(
            applicationId, 1L, 1L, "REFUSED", AutoGrantedState.MANUAL, Instant.now());

    ApplicationEvolve.apply(state, event);

    assertThat(state.overallDecision).isEqualTo("REFUSED");
  }

  @ParameterizedTest
  @CsvSource({"GRANTED,APPLICATION_GRANTED", "REFUSED,APPLICATION_REFUSED"})
  void givenDecisionEvent_whenApplied_thenUpdatesApplicationStatus(
      String overallDecision, String expectedStatus) {
    ApplicationState state = new ApplicationState();

    ApplicationEvolve.apply(
        state,
        new ApplicationDecisionMadeEvent(
            UUID.randomUUID(), 2L, 2L, overallDecision, AutoGrantedState.MANUAL, Instant.now()));

    assertThat(state.status).isEqualTo(expectedStatus);
  }

  @Test
  void givenDecisionEventWithoutOverallDecision_whenApplied_thenRetainsCurrentApplicationStatus() {
    ApplicationState state = new ApplicationState();
    state.status = ApplicationStatus.APPLICATION_SUBMITTED.getValue();

    ApplicationEvolve.apply(
        state,
        new ApplicationDecisionMadeEvent(
            UUID.randomUUID(), 2L, 2L, null, AutoGrantedState.MANUAL, Instant.now()));

    assertThat(state.status).isEqualTo(ApplicationStatus.APPLICATION_SUBMITTED.getValue());
  }

  @Test
  void givenDocumentUploadEvents_whenApplied_thenAppendsMetadataInUploadOrder() {
    ApplicationState state = new ApplicationState();
    UUID applicationId = UUID.randomUUID();
    UUID firstDocumentId = UUID.randomUUID();
    UUID secondDocumentId = UUID.randomUUID();

    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            applicationId,
            firstDocumentId,
            "GATEWAY_EVIDENCE",
            Instant.parse("2026-09-28T10:00:00Z"),
            12L,
            "application/pdf",
            "first-checksum",
            "CIVIL_APPLY"));
    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            applicationId,
            secondDocumentId,
            "INVOICE",
            Instant.parse("2026-09-28T10:01:00Z"),
            13L,
            "application/pdf",
            "second-checksum",
            "CIVIL_APPLY"));

    assertThat(state.uploadedDocuments)
        .extracting(DocumentMetadata::documentId)
        .containsExactly(firstDocumentId, secondDocumentId);
    assertThat(state.uploadedDocuments.getFirst().documentType()).isEqualTo("GATEWAY_EVIDENCE");
  }

  @Test
  void replayingAnOlderTimestampedTypeChangeKeepsTheLatestModificationTime() {
    UUID applicationId = UUID.randomUUID();
    UUID documentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T10:01:00Z");
    ApplicationState state = new ApplicationState();
    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            applicationId,
            documentId,
            "GATEWAY_EVIDENCE",
            uploadedAt,
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY"));

    ApplicationEvolve.apply(
        state,
        new ApplicationDraftDocumentTypeUpdatedEvent(
            applicationId, documentId, "COURT_ORDER", uploadedAt.minusSeconds(1)));

    assertThat(state.getUploadedDocuments())
        .extracting(DocumentMetadata::documentType)
        .containsExactly("COURT_ORDER");
    assertThat(state.getModifiedAt()).isEqualTo(uploadedAt);
  }

  @Test
  void deletingOneDraftDocumentPreservesOtherDocumentsAndSetsInitialModifiedAt() {
    UUID applicationId = UUID.randomUUID();
    UUID deletedDocumentId = UUID.randomUUID();
    UUID keptDocumentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T10:00:00Z");
    ApplicationState state = new ApplicationState();
    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            applicationId,
            deletedDocumentId,
            "GATEWAY_EVIDENCE",
            uploadedAt,
            12L,
            "application/pdf",
            "checksum-1",
            "CIVIL_APPLY",
            null,
            ".pdf",
            "first.pdf"));
    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            applicationId,
            keptDocumentId,
            "INVOICE",
            uploadedAt,
            14L,
            "application/pdf",
            "checksum-2",
            "CIVIL_APPLY",
            null,
            ".pdf",
            "second.pdf"));
    state.modifiedAt = null;
    Instant deletedAt = uploadedAt.plusSeconds(30);

    ApplicationEvolve.apply(
        state,
        new ApplicationDraftDocumentDeletedEvent(applicationId, deletedDocumentId, deletedAt));

    assertThat(state.uploadedDocuments)
        .extracting(DocumentMetadata::documentId, DocumentMetadata::deleted)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(deletedDocumentId, true),
            org.assertj.core.groups.Tuple.tuple(keptDocumentId, false));
    assertThat(state.draftDocumentFilenames)
        .containsExactlyEntriesOf(Map.of(keptDocumentId, "second.pdf"));
    assertThat(state.getModifiedAt()).isEqualTo(deletedAt);
  }

  @Test
  void updatingDraftDocumentTypeIgnoresOtherAndDeletedDocuments() {
    UUID applicationId = UUID.randomUUID();
    UUID activeDocumentId = UUID.randomUUID();
    UUID deletedDocumentId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-28T10:00:00Z");
    Instant deletedAt = uploadedAt.plusSeconds(10);
    Instant updatedAt = uploadedAt.plusSeconds(20);
    ApplicationState state = new ApplicationState();
    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            applicationId,
            activeDocumentId,
            "GATEWAY_EVIDENCE",
            uploadedAt,
            12L,
            "application/pdf",
            "checksum-1",
            "CIVIL_APPLY"));
    ApplicationEvolve.apply(
        state,
        new ApplicationDocumentUploadedEvent(
            applicationId,
            deletedDocumentId,
            "INVOICE",
            uploadedAt,
            14L,
            "application/pdf",
            "checksum-2",
            "CIVIL_APPLY"));
    ApplicationEvolve.apply(
        state,
        new ApplicationDraftDocumentDeletedEvent(applicationId, deletedDocumentId, deletedAt));

    ApplicationEvolve.apply(
        state,
        new ApplicationDraftDocumentTypeUpdatedEvent(
            applicationId, activeDocumentId, "COURT_ORDER", updatedAt));
    ApplicationEvolve.apply(
        state,
        new ApplicationDraftDocumentTypeUpdatedEvent(
            applicationId, deletedDocumentId, "COURT_ORDER", updatedAt.plusSeconds(10)));

    assertThat(state.uploadedDocuments)
        .extracting(DocumentMetadata::documentId, DocumentMetadata::documentType)
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(activeDocumentId, "COURT_ORDER"),
            org.assertj.core.groups.Tuple.tuple(deletedDocumentId, "INVOICE"));
    assertThat(state.getModifiedAt()).isEqualTo(updatedAt.plusSeconds(10));
  }

  @Test
  void givenSubmittedHistory_whenFolded_thenContentMatchesStoredApplicationData() {
    UUID applicationId = UUID.randomUUID();
    Instant at = Instant.parse("2026-11-02T10:00:00Z");
    ApplicationCreationDetails details = applicationCreationDetails(applicationId);
    UUID firstProceedingId = details.proceedings().getFirst().getId();
    UUID secondProceedingId = UUID.randomUUID();
    ApplicationMeritsDecision granted = new ApplicationMeritsDecision("GRANTED", "r1", "j1");
    ApplicationMeritsDecision refused = new ApplicationMeritsDecision("REFUSED", "r2", "j2");
    Map<String, Object> certificate = Map.of("reference", "CERT-1");
    ApplicationState state = new ApplicationState();

    ApplicationEvolve.apply(
        state, ApplicationDecider.decideSubmitDraft(applicationId, 0L, "fingerprint", details));
    ApplicationEvolve.apply(
        state, new ApplicationReadyForManualAssessmentEvent(applicationId, 1L, 1L, at));
    ApplicationEvolve.apply(state, new NoteCreatedEvent(applicationId, 2L, at, "note"));
    ApplicationEvolve.apply(
        state,
        new ApplicationDecisionMadeEvent(
            applicationId,
            2L,
            3L,
            "GRANTED",
            AutoGrantedState.MANUAL,
            at,
            "fp1",
            Map.of(firstProceedingId, granted),
            certificate,
            "first"));
    ApplicationEvolve.apply(
        state,
        new ApplicationDecisionMadeEvent(
            applicationId,
            3L,
            4L,
            "REFUSED",
            AutoGrantedState.MANUAL,
            at,
            "fp2",
            Map.of(secondProceedingId, refused),
            null,
            "second"));

    assertThat(state.content)
        .isEqualTo(
            ApplicationDataPayload.from(details)
                .withManualAssessmentRequired()
                .withNote("note", at)
                .withDecision(
                    "GRANTED",
                    AutoGrantedState.MANUAL,
                    Map.of(firstProceedingId, granted),
                    certificate,
                    "first")
                .withDecision(
                    "REFUSED",
                    AutoGrantedState.MANUAL,
                    Map.of(firstProceedingId, granted, secondProceedingId, refused),
                    null,
                    "second"));
    assertThat(state.proceedingIds).containsExactly(firstProceedingId);
    assertThat(state.decisionRequestFingerprint).isEqualTo("fp2");
    assertThat(state.proceedingDecisions)
        .containsExactlyInAnyOrderEntriesOf(
            Map.of(firstProceedingId, "GRANTED", secondProceedingId, "REFUSED"));
  }

  @Test
  void givenAnyPartOfTheContentErased_whenFolded_thenContentIsErased() {
    UUID applicationId = UUID.randomUUID();
    Instant at = Instant.parse("2026-11-02T10:00:00Z");
    ApplicationCreatedEvent created =
        ApplicationDecider.decideSubmitDraft(
            applicationId, 0L, "fingerprint", applicationCreationDetails(applicationId));
    ApplicationUpdatedEvent updated =
        new ApplicationUpdatedEvent(
            applicationId,
            1L,
            1L,
            "APPLICATION_SUBMITTED",
            "APPLICATION_SUBMITTED",
            at,
            created.proceedingIds(),
            created.content());

    assertThat(fold(withoutContent(created)).content()).isEmpty();
    assertThat(fold(created, withoutContent(updated)).content()).isEmpty();
    assertThat(fold(withoutContent(created), updated).content()).isEmpty();
    assertThat(fold(created, new NoteCreatedEvent(applicationId, 1L, at)).content()).isEmpty();
  }

  @Test
  void givenErasedDraftFilename_whenSubmitted_thenContentKeepsOnlyRemainingFilenames() {
    UUID applicationId = UUID.randomUUID();
    UUID keptDocumentId = UUID.randomUUID();
    UUID erasedDocumentId = UUID.randomUUID();
    ApplicationState state = new ApplicationState();
    state.draftDocumentFilenames.put(keptDocumentId, "evidence.pdf");
    state.draftDocumentFilenames.put(erasedDocumentId, null);

    ApplicationEvolve.apply(
        state,
        ApplicationDecider.decideSubmitDraft(
            applicationId, 0L, "fingerprint", applicationCreationDetails(applicationId)));

    assertThat(state.content.documentFilenames())
        .containsExactlyEntriesOf(Map.of(keptDocumentId, "evidence.pdf"));
  }

  @Test
  void givenSubmittedWithoutDraft_whenFolded_thenTracksCreationAndLatestChange() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreatedEvent created =
        ApplicationDecider.decideSubmitDraft(
            applicationId, 0L, "fingerprint", applicationCreationDetails(applicationId));
    Instant notedAt = created.occurredAt().plusSeconds(60);

    ApplicationState state =
        fold(created, new NoteCreatedEvent(applicationId, 1L, notedAt, "note"));

    assertThat(state.createdAt).isEqualTo(created.occurredAt());
    assertThat(state.submittedAt).isEqualTo(created.occurredAt());
    assertThat(state.modifiedAt).isEqualTo(notedAt);
    assertThat(state.potentialDuplicates()).contains(created.potentialDuplicates());
  }

  private static ApplicationState fold(Object... events) {
    ApplicationState state = new ApplicationState();
    for (Object event : events) {
      switch (event) {
        case ApplicationCreatedEvent created -> ApplicationEvolve.apply(state, created);
        case ApplicationUpdatedEvent updated -> ApplicationEvolve.apply(state, updated);
        case NoteCreatedEvent note -> ApplicationEvolve.apply(state, note);
        default -> throw new IllegalArgumentException(event.toString());
      }
    }
    return state;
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

  private static ApplicationUpdatedEvent withoutContent(ApplicationUpdatedEvent event) {
    return new ApplicationUpdatedEvent(
        event.applicationId(),
        event.applicationVersion(),
        event.applicationDataVersion(),
        event.previousStatus(),
        event.status(),
        event.occurredAt(),
        event.proceedingIds(),
        null);
  }
}
