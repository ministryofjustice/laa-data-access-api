package uk.gov.justice.laa.dstew.access.command.application;

import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationStatus;
import uk.gov.justice.laa.dstew.access.applicationcontent.DecisionValue;
import uk.gov.justice.laa.dstew.access.command.application.certificate.ApplicationCertificateUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationMeritsDecision;
import uk.gov.justice.laa.dstew.access.command.application.decision.ApplicationDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftReplacedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ready.ApplicationReadyForManualAssessmentEvent;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemUnassigned;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.model.PotentialDuplicate;

/** Event-fold functions for {@link ApplicationState}. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ApplicationEvolve {

  private static void applyDraftStarted(
      ApplicationState state,
      UUID applicationId,
      int schemaVersion,
      @Nullable String requestFingerprint,
      Instant occurredAt,
      @Nullable String officeCode,
      @Nullable String laaReference,
      @Nullable Map<String, Object> applicationContent,
      @Nullable List<PotentialDuplicate> potentialDuplicates,
      @Nullable Map<String, Object> stash,
      boolean versionedDraft) {
    state.applicationId = applicationId;
    state.schemaVersion = schemaVersion;
    state.requestFingerprint = requestFingerprint;
    state.officeCode = officeCode;
    state.laaReference = laaReference;
    state.draftStash = stash;
    state.versionedDraft = versionedDraft;
    state.draftApplicationContent = applicationContent;
    state.draftPotentialDuplicates = potentialDuplicates;
    if (state.createdAt == null) {
      state.createdAt = occurredAt;
      state.modifiedAt = occurredAt;
    }
  }

  /** Applies an {@link ApplicationCreatedEvent} to the given state. */
  public static void apply(ApplicationState state, ApplicationCreatedEvent event) {
    state.submissionRecorded = true;
    state.applicationId = event.applicationId();
    state.schemaVersion = event.schemaVersion();
    state.requestFingerprint = event.requestFingerprint();
    state.status = event.status();
    if (!state.versionedDraft) {
      state.officeCode = event.officeCode();
    }
    state.autoGranted = AutoGrantedState.PENDING;
    state.applicationDataVersion = event.applicationDataVersion();
    state.applicationVersion = event.applicationVersion();
    state.laaReference = event.laaReference();
    state.proceedingIds.clear();
    state.proceedingIds.addAll(event.proceedingIds());
    state.decisionRequestFingerprint = null;
    state.proceedingDecisions.clear();
    state.content = createdContent(state, event);
    state.potentialDuplicates = event.potentialDuplicates();
    if (state.createdAt == null) {
      state.createdAt = event.occurredAt();
    }
    state.submittedAt = event.occurredAt();
    state.modifiedAt = event.occurredAt();
    state.draftStash = null;
    state.draftApplicationContent = null;
    state.draftPotentialDuplicates = null;
    state.draftDocumentFilenames.clear();
  }

  /** Applies an {@link ApplicationDraftStartedEvent} to the given state. */
  public static void apply(ApplicationState state, ApplicationDraftStartedEvent event) {
    applyDraftStarted(
        state,
        event.applicationId(),
        event.schemaVersion(),
        event.requestFingerprint(),
        event.occurredAt(),
        event.officeCode(),
        event.laaReference(),
        event.applicationContent(),
        event.potentialDuplicates(),
        null,
        false);
  }

  /** Applies a {@link ApplicationDraftCreatedEvent} to the given state. */
  public static void apply(ApplicationState state, ApplicationDraftCreatedEvent event) {
    applyDraftStarted(
        state,
        event.applicationId(),
        event.schemaVersion(),
        event.requestFingerprint(),
        event.occurredAt(),
        event.officeCode(),
        event.laaReference(),
        event.applicationContent(),
        event.potentialDuplicates(),
        event.stash(),
        true);
  }

  /** Applies a versioned replacement without changing previously recorded document filenames. */
  public static void apply(ApplicationState state, ApplicationDraftReplacedEvent event) {
    state.applicationVersion = event.applicationVersion();
    state.modifiedAt = event.occurredAt();
    state.laaReference = event.laaReference();
    state.draftApplicationContent = event.applicationContent();
    state.draftPotentialDuplicates = event.potentialDuplicates();
    state.draftStash = event.stash();
  }

  /** Applies an {@link ApplicationUpdatedEvent} to the given state. */
  public static void apply(ApplicationState state, ApplicationUpdatedEvent event) {
    state.status = event.status();
    state.modifiedAt = event.occurredAt();
    state.applicationVersion = event.applicationVersion();
    state.applicationDataVersion = event.applicationDataVersion();
    state.autoGranted = event.enteredSubmitted() ? AutoGrantedState.PENDING : state.autoGranted;
    state.proceedingIds.clear();
    state.proceedingIds.addAll(event.proceedingIds());
    if (event.enteredSubmitted()) {
      state.decisionRequestFingerprint = null;
      state.proceedingDecisions.clear();
    }
    var update = event.content();
    state.content =
        state.content == null || update == null
            ? null
            : state.content.withApplicationUpdate(
                update.client(),
                update.provider(),
                update.opponents(),
                update.submittedAt(),
                update.usedDelegatedFunctions(),
                update.categoryOfLaw(),
                update.matterType(),
                update.categoryOfLawCode(),
                update.matterTypeCode(),
                update.proceedings(),
                event.enteredSubmitted());
  }

  /** Applies an {@link ApplicationDecisionMadeEvent} to the given state. */
  public static void apply(ApplicationState state, ApplicationDecisionMadeEvent event) {
    if (event.overallDecision() != null) {
      state.status =
          DecisionValue.valueOf(event.overallDecision()).equals(DecisionValue.REFUSED)
              ? ApplicationStatus.APPLICATION_REFUSED.getValue()
              : ApplicationStatus.APPLICATION_GRANTED.getValue();
    }
    state.modifiedAt = event.occurredAt();
    state.applicationVersion = event.applicationVersion();
    state.applicationDataVersion = event.applicationDataVersion();
    state.autoGranted = event.autoGranted();
    state.overallDecision = event.overallDecision();
    state.decisionRequestFingerprint = event.decisionRequestFingerprint();
    state.proceedingDecisions.putAll(event.proceedingDecisions());
    if (state.content != null) {
      state.content =
          state.content.withDecision(
              event.overallDecision(),
              event.autoGranted(),
              mergedMeritsDecisions(state.content, event),
              event.certificate(),
              event.eventDescription());
    }
  }

  /** Applies a certificate replacement without changing the Application's decision state. */
  public static void apply(ApplicationState state, ApplicationCertificateUpdatedEvent event) {
    state.applicationDataVersion = event.applicationDataVersion();
    if (state.content != null) {
      state.content = state.content.withCertificate(event.certificate());
    }
  }

  /** Applies an {@link ApplicationReadyForManualAssessmentEvent} to the given state. */
  public static void apply(ApplicationState state, ApplicationReadyForManualAssessmentEvent event) {
    state.modifiedAt = event.occurredAt();
    state.applicationVersion = event.applicationVersion();
    state.applicationDataVersion = event.applicationDataVersion();
    state.autoGranted = AutoGrantedState.MANUAL;
    if (state.content != null) {
      state.content = state.content.withManualAssessmentRequired();
    }
  }

  /** Applies a generic direct assignment event to the owning application state. */
  public static void apply(ApplicationState state, WorkItemAssigned event) {
    state.assignmentVersion = event.assignmentVersion();
    state.caseworkerId = event.caseworkerId();
    state.modifiedAt = event.occurredAt();
  }

  /** Applies a generic direct unassignment event to the owning application state. */
  public static void apply(ApplicationState state, WorkItemUnassigned event) {
    state.assignmentVersion = event.assignmentVersion();
    state.caseworkerId = null;
    state.modifiedAt = event.occurredAt();
  }

  /** Applies a {@link NoteCreatedEvent} to the given state. */
  public static void apply(ApplicationState state, NoteCreatedEvent event) {
    state.applicationDataVersion = event.applicationDataVersion();
    state.modifiedAt = event.occurredAt();
    // applicationVersion intentionally not updated — notes are decoupled from optimistic locking
    state.content =
        state.content == null || event.noteText() == null
            ? null
            : state.content.withNote(event.noteText(), event.occurredAt());
  }

  /** Applies an {@link ApplicationDocumentUploadedEvent} to the given state. */
  public static void apply(ApplicationState state, ApplicationDocumentUploadedEvent event) {
    state.uploadedDocuments.add(
        new DocumentMetadata(
            event.documentId(),
            event.documentType(),
            event.uploadedAt(),
            event.size(),
            event.contentType(),
            event.checksum(),
            event.sourceService(),
            false,
            event.fileSuffix()));
    state.draftDocumentFilenames.put(event.documentId(), event.originalFilename());
    state.modifiedAt = event.uploadedAt();
    if (event.applicationDataVersion() != null) {
      state.applicationDataVersion = event.applicationDataVersion();
    }
  }

  /** Removes the filename and marks the metadata deleted without advancing the draft version. */
  public static void apply(ApplicationState state, ApplicationDraftDocumentDeletedEvent event) {
    state.uploadedDocuments.replaceAll(
        document ->
            document.documentId().equals(event.documentId())
                ? document.withDeleted(true)
                : document);
    state.draftDocumentFilenames.remove(event.documentId());
    advanceDocumentModifiedAt(state, event.occurredAt());
  }

  /** Applies a document classification change without advancing the Application version. */
  public static void apply(ApplicationState state, ApplicationDraftDocumentTypeUpdatedEvent event) {
    state.uploadedDocuments.replaceAll(
        document ->
            document.documentId().equals(event.documentId()) && !document.deleted()
                ? document.withDocumentType(event.documentType())
                : document);
    advanceDocumentModifiedAt(state, event.occurredAt());
  }

  private static void advanceDocumentModifiedAt(ApplicationState state, Instant occurredAt) {
    if (state.modifiedAt == null || occurredAt.isAfter(state.modifiedAt)) {
      state.modifiedAt = occurredAt;
    }
  }

  private static @Nullable ApplicationDataPayload createdContent(
      ApplicationState state, ApplicationCreatedEvent event) {
    if (event.content() == null) {
      return null;
    }
    ApplicationDataPayload payload =
        ApplicationDataPayload.from(event.laaReference(), event.content());
    for (var filename : state.draftDocumentFilenames.entrySet()) {
      if (filename.getValue() != null) {
        payload = payload.withDocumentFilename(filename.getKey(), filename.getValue());
      }
    }
    return payload;
  }

  private static Map<UUID, ApplicationMeritsDecision> mergedMeritsDecisions(
      ApplicationDataPayload current, ApplicationDecisionMadeEvent event) {
    Map<UUID, ApplicationMeritsDecision> merged =
        new HashMap<>(Objects.requireNonNullElse(current.meritsDecisions(), Map.of()));
    merged.putAll(Objects.requireNonNullElse(event.meritsDecisions(), Map.of()));
    return merged;
  }
}
