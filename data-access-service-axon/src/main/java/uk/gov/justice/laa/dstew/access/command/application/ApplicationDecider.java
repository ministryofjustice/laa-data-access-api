package uk.gov.justice.laa.dstew.access.command.application;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.NoArgsConstructor;
import org.jspecify.annotations.Nullable;
import uk.gov.justice.laa.dstew.access.applicationcontent.DecisionValue;
import uk.gov.justice.laa.dstew.access.applicationcontent.ParsedAppContentDetails;
import uk.gov.justice.laa.dstew.access.applicationcontent.Proceeding;
import uk.gov.justice.laa.dstew.access.command.application.data.ApplicationMeritsDecision;
import uk.gov.justice.laa.dstew.access.command.application.decision.ApplicationDecisionMadeEvent;
import uk.gov.justice.laa.dstew.access.command.application.decision.MakeApplicationDecisionCommand;
import uk.gov.justice.laa.dstew.access.command.application.decision.MakeDecisionProceeding;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftStartedEvent;
import uk.gov.justice.laa.dstew.access.command.application.draft.ApplicationDraftUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.note.CreateNoteCommand;
import uk.gov.justice.laa.dstew.access.command.application.note.NoteCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.ready.MarkApplicationReadyCommand;
import uk.gov.justice.laa.dstew.access.command.application.ready.ReadyApplicationResult;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.update.UpdateApplicationCommand;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssigned;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssignmentChange;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemAssignmentConflictException;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemType;
import uk.gov.justice.laa.dstew.access.command.worklist.WorkItemUnassigned;
import uk.gov.justice.laa.dstew.access.exception.ApplicationAutoGrantOutcomeConflictException;
import uk.gov.justice.laa.dstew.access.exception.ApplicationCreationConflictException;
import uk.gov.justice.laa.dstew.access.exception.ApplicationVersionConflictException;
import uk.gov.justice.laa.dstew.access.exception.InvalidApplicationStateException;
import uk.gov.justice.laa.dstew.access.exception.ResourceNotFoundException;
import uk.gov.justice.laa.dstew.access.validation.ValidationException;

/** Decision functions: derive events from current state and command inputs. */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class ApplicationDecider {

  /** Returns whether the application is an active manual-assessment work item. */
  public static boolean isActiveWorkItem(ApplicationState state) {
    return state.autoGranted == AutoGrantedState.MANUAL && state.overallDecision == null;
  }

  /**
   * Validates that the state is the active work item {@code workItemId} at the expected assignment
   * version. Messages are identical to the existing ApplicationCommandHandlerSupport checks.
   */
  public static void validateDirectWorkItem(
      @Nullable ApplicationState state, UUID workItemId, long expectedAssignmentVersion) {
    if (state == null || state.applicationId == null || !state.applicationId.equals(workItemId)) {
      throw new ResourceNotFoundException("No application work item found with id: " + workItemId);
    }
    if (!isActiveWorkItem(state)) {
      throw new ResourceNotFoundException("Application work item is not active: " + workItemId);
    }
    if (expectedAssignmentVersion != state.assignmentVersion) {
      throw new WorkItemAssignmentConflictException(workItemId, "the assignment version is stale");
    }
  }

  /** Validates that {@code state} is an active, unassigned work item at the expected version. */
  public static void validateAssignable(
      @Nullable ApplicationState state, UUID workItemId, long expectedAssignmentVersion) {
    validateDirectWorkItem(state, workItemId, expectedAssignmentVersion);
    if (state.caseworkerId != null) {
      throw new WorkItemAssignmentConflictException(workItemId, "it is already assigned");
    }
  }

  /** Validates that {@code state} is an active, assigned work item at the expected version. */
  public static void validateUnassignable(
      @Nullable ApplicationState state, UUID workItemId, long expectedAssignmentVersion) {
    validateDirectWorkItem(state, workItemId, expectedAssignmentVersion);
    if (state.caseworkerId == null) {
      throw new WorkItemAssignmentConflictException(workItemId, "it is already unassigned");
    }
  }

  /** Returns the event assigning {@code state} to {@code caseworkerId}; validate it first. */
  public static WorkItemAssigned decideAssign(
      ApplicationState state, UUID caseworkerId, Instant occurredAt) {
    return new WorkItemAssigned(
        state.applicationId,
        WorkItemType.APPLICATION,
        state.applicationId,
        state.applicationVersion,
        state.assignmentVersion + 1,
        caseworkerId,
        occurredAt);
  }

  /** Returns the event returning {@code state} to the open list; validate it first. */
  public static WorkItemUnassigned decideUnassign(ApplicationState state, Instant occurredAt) {
    return new WorkItemUnassigned(
        state.applicationId,
        WorkItemType.APPLICATION,
        state.applicationId,
        state.applicationVersion,
        state.assignmentVersion + 1,
        occurredAt);
  }

  /**
   * Returns the event that moves an application's assignment from its current caseworker to {@code
   * targetCaseworkerId} (null = unassigned), or empty when they are already equal.
   */
  public static Optional<WorkItemAssignmentChange> decideAssignmentChange(
      UUID applicationId,
      long itemVersion,
      long currentAssignmentVersion,
      @Nullable UUID currentCaseworkerId,
      @Nullable UUID targetCaseworkerId,
      Instant occurredAt) {
    if (Objects.equals(currentCaseworkerId, targetCaseworkerId)) {
      return Optional.empty();
    }
    if (targetCaseworkerId == null) {
      return Optional.of(
          new WorkItemUnassigned(
              applicationId,
              WorkItemType.APPLICATION,
              applicationId,
              itemVersion,
              currentAssignmentVersion + 1,
              occurredAt));
    }
    return Optional.of(
        new WorkItemAssigned(
            applicationId,
            WorkItemType.APPLICATION,
            applicationId,
            itemVersion,
            currentAssignmentVersion + 1,
            targetCaseworkerId,
            occurredAt));
  }

  /**
   * Returns the assignment change for a linked-group member, or empty when it is not active or
   * unchanged.
   */
  public static Optional<WorkItemAssignmentChange> decideGroupMemberAssignment(
      ApplicationState state, @Nullable UUID targetCaseworkerId, Instant occurredAt) {
    if (!isActiveWorkItem(state)) {
      return Optional.empty();
    }
    return decideAssignmentChange(
        state.applicationId,
        state.applicationVersion,
        state.assignmentVersion,
        state.caseworkerId,
        targetCaseworkerId,
        occurredAt);
  }

  /**
   * Returns a singleton {@link ApplicationCreatedEvent} for a new application, an empty list for an
   * idempotent retry with the same fingerprint and schema version, or throws {@link
   * ApplicationCreationConflictException} on a conflicting retry.
   *
   * @param details {@code null} when the aggregate already exists
   */
  public static List<Object> decideCreate(
      ApplicationState state,
      UUID applicationId,
      int schemaVersion,
      String fingerprint,
      ApplicationCreationDetails details,
      long applicationDataVersion) {

    if (state.applicationId != null) {
      if (state.submissionRecorded
          && Objects.equals(state.requestFingerprint, fingerprint)
          && state.schemaVersion == schemaVersion) {
        return Collections.emptyList();
      }
      throw new ApplicationCreationConflictException(state.applicationId);
    }

    return List.of(
        buildApplicationCreatedEvent(
            applicationId, applicationDataVersion, fingerprint, details, 0L));
  }

  /**
   * Decides whether a repeated draft start is an idempotent retry.
   *
   * <p>Returns an empty list for an identical retry while the Application remains in draft, or
   * throws {@link ApplicationCreationConflictException} for a conflicting retry or when the
   * Application has already been fully created.
   *
   * @throws IllegalStateException if the Application does not exist yet
   */
  public static List<Object> decideStartDraft(
      ApplicationState state, int schemaVersion, String fingerprint) {
    if (state.applicationId == null) {
      throw new IllegalStateException("No Application draft to compare a retry against");
    }
    return decideExistingDraft(state, schemaVersion, fingerprint);
  }

  /**
   * Decides whether to start an Application draft or treat the command as an idempotent retry.
   *
   * <p>Returns {@code draft} for a new draft, an empty list for an identical retry while the
   * Application remains in draft, or throws {@link ApplicationCreationConflictException} for a
   * conflicting retry or when the Application has already been fully created. Only kept fields of
   * {@code draft} are compared, so the decision is the same once its content is erased.
   */
  public static List<Object> decideStartDraft(
      ApplicationState state, ApplicationDraftStartedEvent draft) {
    if (state.applicationId != null) {
      return decideExistingDraft(state, draft.schemaVersion(), draft.requestFingerprint());
    }
    return List.of(draft);
  }

  /** Decides whether to start a versioned draft or treat the command as an idempotent retry. */
  public static List<Object> decideStartDraft(
      ApplicationState state, ApplicationDraftCreatedEvent draft) {
    if (state.applicationId != null) {
      return decideExistingDraft(state, draft.schemaVersion(), draft.requestFingerprint());
    }
    return List.of(draft);
  }

  private static List<Object> decideExistingDraft(
      ApplicationState state, int schemaVersion, String fingerprint) {
    boolean stillDraft = state.status == null;
    if (stillDraft
        && Objects.equals(state.requestFingerprint, fingerprint)
        && state.schemaVersion == schemaVersion) {
      return Collections.emptyList();
    }
    throw new ApplicationCreationConflictException(state.applicationId);
  }

  /** Returns the {@link ApplicationDraftUpdatedEvent} recording a mutation of a draft body. */
  public static ApplicationDraftUpdatedEvent decideDraftUpdated(
      UUID applicationId, Instant occurredAt) {
    return new ApplicationDraftUpdatedEvent(applicationId, occurredAt);
  }

  /**
   * Returns the {@link ApplicationCreatedEvent} for a draft being submitted, using the same event
   * type emitted by a direct {@link CreateApplicationCommand}.
   */
  public static ApplicationCreatedEvent decideSubmitDraft(
      UUID applicationId,
      long applicationDataVersion,
      String fingerprint,
      ApplicationCreationDetails details) {
    return decideSubmitDraft(applicationId, applicationDataVersion, fingerprint, details, 0L);
  }

  /** Preserves the current application version when a versioned draft is submitted. */
  public static ApplicationCreatedEvent decideSubmitDraft(
      UUID applicationId,
      long applicationDataVersion,
      String fingerprint,
      ApplicationCreationDetails details,
      long applicationVersion) {
    return buildApplicationCreatedEvent(
        applicationId, applicationDataVersion, fingerprint, details, applicationVersion);
  }

  /**
   * Validates the command and returns an {@link ApplicationDecisionMadeEvent}. Proceedings are
   * checked against the kept proceeding IDs, so the decision is the same once content is erased.
   */
  public static ApplicationDecisionMadeEvent decideDecision(
      ApplicationState state,
      MakeApplicationDecisionCommand command,
      AutoGrantedState autoGranted) {

    if (command.expectedApplicationVersion() != state.applicationVersion) {
      throw new ApplicationVersionConflictException(
          command.applicationId(), command.expectedApplicationVersion());
    }
    validateDecision(command);

    Set<UUID> linkedProceedingIds = new HashSet<>(state.proceedingIds);
    List<UUID> unknownProceedingIds =
        command.proceedings().stream()
            .map(MakeDecisionProceeding::proceedingId)
            .distinct()
            .filter(id -> !linkedProceedingIds.contains(id))
            .toList();
    if (!unknownProceedingIds.isEmpty()) {
      throw new ResourceNotFoundException(
          "No proceeding found with id: "
              + unknownProceedingIds.stream().map(UUID::toString).collect(Collectors.joining(",")));
    }
    Map<UUID, ApplicationMeritsDecision> meritsDecisions = new HashMap<>();
    command
        .proceedings()
        .forEach(
            proceeding ->
                meritsDecisions.put(
                    proceeding.proceedingId(),
                    new ApplicationMeritsDecision(
                        proceeding.decision(), proceeding.reason(), proceeding.justification())));
    return new ApplicationDecisionMadeEvent(
        state.applicationId,
        state.applicationVersion + 1,
        state.applicationDataVersion + 1,
        command.overallDecision(),
        autoGranted,
        command.occurredAt(),
        command.requestFingerprint(),
        Map.copyOf(meritsDecisions),
        DecisionValue.GRANTED.name().equals(command.overallDecision())
            ? command.certificate()
            : null,
        command.eventDescription());
  }

  /** Validates an ordinary decision, which always records manual assessment. */
  public static ApplicationDecisionMadeEvent decideDecision(
      ApplicationState state, MakeApplicationDecisionCommand command) {
    return decideDecision(state, command, AutoGrantedState.MANUAL);
  }

  /**
   * Returns whether an automatic grant has already been recorded for the same request, compared by
   * the kept fingerprint so that the answer is the same once content is erased.
   */
  public static boolean isSameAutoGrantRequest(ApplicationState state, String requestFingerprint) {
    return Objects.equals(state.decisionRequestFingerprint, requestFingerprint);
  }

  /** Ensures a standalone manual decision is made by its current assignment owner. */
  public static void validateManualDecisionAssignment(
      ApplicationState state, MakeApplicationDecisionCommand command) {
    if (command.expectedApplicationVersion() != state.applicationVersion) {
      throw new ApplicationVersionConflictException(
          command.applicationId(), command.expectedApplicationVersion());
    }
    if (state.autoGranted != AutoGrantedState.MANUAL) {
      throw new ApplicationAutoGrantOutcomeConflictException(command.applicationId());
    }
    // Deprecated constructors are retained for internal migration compatibility. The HTTP use case
    // rejects a missing caseworker before this aggregate is dispatched.
    if (command.caseworkerId() == null) {
      return;
    }
    if (state.overallDecision != null) {
      throw assignmentConflict(command, "it is not an active manual work item");
    }
    if (state.caseworkerId == null) {
      throw assignmentConflict(command, "it is unassigned");
    }
    if (!state.caseworkerId.equals(command.caseworkerId())) {
      throw assignmentConflict(command, "the supplied caseworker is not its current assignee");
    }
  }

  private static WorkItemAssignmentConflictException assignmentConflict(
      MakeApplicationDecisionCommand command, String reason) {
    return new WorkItemAssignmentConflictException(command.applicationId(), reason);
  }

  /** Returns a {@link NoteCreatedEvent}. */
  public static NoteCreatedEvent decideNote(ApplicationState state, CreateNoteCommand command) {
    return new NoteCreatedEvent(
        state.applicationId,
        state.applicationDataVersion + 1,
        command.occurredAt(),
        command.noteText());
  }

  /** Validates an idempotent transition to manual-assessment readiness. */
  public static ReadyApplicationResult decideReady(
      ApplicationState state, MarkApplicationReadyCommand command) {
    if (state.autoGranted == AutoGrantedState.MANUAL) {
      return ReadyApplicationResult.ALREADY_RECORDED;
    }
    if (state.autoGranted == AutoGrantedState.AUTOGRANTED) {
      throw new ApplicationAutoGrantOutcomeConflictException(command.applicationId());
    }
    if (!"APPLICATION_SUBMITTED".equals(state.status)) {
      throw new InvalidApplicationStateException(command.applicationId(), state.status);
    }
    if (command.expectedApplicationVersion() != null
        && command.expectedApplicationVersion() != state.applicationVersion) {
      throw new ApplicationVersionConflictException(
          command.applicationId(), command.expectedApplicationVersion());
    }
    return ReadyApplicationResult.RECORDED;
  }

  /** Returns the next replayable state transition for an Application update. */
  public static ApplicationUpdatedEvent decideUpdate(
      ApplicationState state, UpdateApplicationCommand command, ParsedAppContentDetails content) {
    String nextStatus = command.status() == null ? state.status : command.status();
    return new ApplicationUpdatedEvent(
        state.applicationId,
        state.applicationVersion + 1,
        state.applicationDataVersion + 1,
        state.status,
        nextStatus,
        command.occurredAt(),
        proceedingIds(content.proceedings()),
        content);
  }

  /** Validates that the application holds an overall decision of {@code GRANTED}. */
  public static void validateGranted(ApplicationState state) {
    if (!"GRANTED".equals(state.overallDecision)) {
      throw new ValidationException(
          List.of(
              "Prior authority requires the application to have an overall decision of GRANTED"));
    }
  }

  private static void validateDecision(MakeApplicationDecisionCommand command) {
    List<String> errors = new ArrayList<>();
    if (command.proceedings().isEmpty()) {
      errors.add("The request must contain at least one proceeding");
    }
    if (DecisionValue.GRANTED.name().equals(command.overallDecision())
        && (command.certificate() == null || command.certificate().isEmpty())) {
      errors.add("The request must contain a certificate when overallDecision is GRANTED");
    }
    command.proceedings().stream()
        .filter(p -> p.justification() == null || p.justification().isEmpty())
        .forEach(
            p ->
                errors.add(
                    "The request must contain a refusal justification for proceeding: "
                        + p.proceedingId()));
    Set<UUID> ids = new HashSet<>();
    command.proceedings().stream()
        .map(MakeDecisionProceeding::proceedingId)
        .filter(id -> !ids.add(id))
        .forEach(id -> errors.add("Duplicate proceeding id: " + id));
    if (!errors.isEmpty()) {
      throw new ValidationException(errors);
    }
  }

  private static ApplicationCreatedEvent buildApplicationCreatedEvent(
      UUID applicationId,
      long applicationDataVersion,
      String fingerprint,
      ApplicationCreationDetails details,
      long applicationVersion) {
    return new ApplicationCreatedEvent(
        applicationId,
        applicationDataVersion,
        applicationVersion,
        fingerprint,
        details.status(),
        details.schemaVersion(),
        details.occurredAt(),
        details.potentialDuplicates(),
        details.provider() == null ? null : details.provider().getOfficeCode(),
        details.laaReference(),
        proceedingIds(details.proceedings()),
        ParsedAppContentDetails.builder()
            .client(details.client())
            .provider(details.provider())
            .opponents(details.opponents())
            .categoryOfLaw(details.categoryOfLaw())
            .matterType(details.matterType())
            .categoryOfLawCode(details.categoryOfLawCode())
            .matterTypeCode(details.matterTypeCode())
            .submittedAt(details.submittedAt())
            .usedDelegatedFunctions(details.usedDelegatedFunctions())
            .proceedings(details.proceedings())
            .build());
  }

  private static List<UUID> proceedingIds(List<Proceeding> proceedings) {
    return proceedings == null
        ? List.of()
        : proceedings.stream().filter(Objects::nonNull).map(Proceeding::getId).toList();
  }
}
