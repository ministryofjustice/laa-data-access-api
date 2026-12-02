package uk.gov.justice.laa.dstew.access.command.application.data;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationClient;
import uk.gov.justice.laa.dstew.access.applicationcontent.ApplicationProvider;
import uk.gov.justice.laa.dstew.access.applicationcontent.Opponent;
import uk.gov.justice.laa.dstew.access.applicationcontent.ParsedAppContentDetails;
import uk.gov.justice.laa.dstew.access.applicationcontent.Proceeding;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreationDetails;
import uk.gov.justice.laa.dstew.access.command.application.AutoGrantedState;

/**
 * Sensitive application data stored outside the Axon event stream. Unknown properties are ignored
 * so that rows written before the stored request was removed still load.
 */
@ExcludeFromGeneratedCodeCoverage
@JsonIgnoreProperties(ignoreUnknown = true)
public record ApplicationDataPayload(
    String laaReference,
    ApplicationClient client,
    ApplicationProvider provider,
    List<Opponent> opponents,
    Instant submittedAt,
    Boolean usedDelegatedFunctions,
    String categoryOfLaw,
    String matterType,
    String categoryOfLawCode,
    String matterTypeCode,
    List<Proceeding> proceedings,
    String overallDecision,
    AutoGrantedState autoGranted,
    Map<UUID, ApplicationMeritsDecision> meritsDecisions,
    Map<String, Object> certificate,
    String decisionEventDescription,
    String assignmentEventDescription,
    List<ApplicationNote> notes,
    Map<UUID, String> documentFilenames) {

  /**
   * Normalises a null {@code notes} and {@code opponents} lists to empty lists so that existing
   * {@code application_data} JSONB rows (which pre-date these fields) deserialise cleanly when
   * Jackson passes {@code null} for the absent keys.
   */
  public ApplicationDataPayload {
    notes = notes == null ? List.of() : List.copyOf(notes);
    opponents = opponents == null ? List.of() : List.copyOf(opponents);
    autoGranted = autoGranted == null ? AutoGrantedState.PENDING : autoGranted;
    documentFilenames = documentFilenames == null ? Map.of() : Map.copyOf(documentFilenames);
    Proceeding leadProceeding =
        proceedings == null
            ? null
            : proceedings.stream()
                .filter(Objects::nonNull)
                .filter(proceeding -> Boolean.TRUE.equals(proceeding.getLeadProceeding()))
                .findFirst()
                .orElse(null);
    categoryOfLawCode =
        categoryOfLawCode == null && leadProceeding != null
            ? leadProceeding.getCategoryOfLawCode()
            : categoryOfLawCode;
    matterTypeCode =
        matterTypeCode == null && leadProceeding != null
            ? leadProceeding.getMatterTypeCode()
            : matterTypeCode;
  }

  /** Creates content without document filenames for existing callers. */
  public ApplicationDataPayload(
      String laaReference,
      ApplicationClient client,
      ApplicationProvider provider,
      List<Opponent> opponents,
      Instant submittedAt,
      Boolean usedDelegatedFunctions,
      String categoryOfLaw,
      String matterType,
      List<Proceeding> proceedings,
      String overallDecision,
      AutoGrantedState autoGranted,
      Map<UUID, ApplicationMeritsDecision> meritsDecisions,
      Map<String, Object> certificate,
      String decisionEventDescription,
      String assignmentEventDescription,
      List<ApplicationNote> notes) {
    this(
        laaReference,
        client,
        provider,
        opponents,
        submittedAt,
        usedDelegatedFunctions,
        categoryOfLaw,
        matterType,
        null,
        null,
        proceedings,
        overallDecision,
        autoGranted,
        meritsDecisions,
        certificate,
        decisionEventDescription,
        assignmentEventDescription,
        notes,
        Map.of());
  }

  /** Creates the initial payload from the content carried by an {@code ApplicationCreatedEvent}. */
  public static ApplicationDataPayload from(String laaReference, ParsedAppContentDetails content) {
    return new ApplicationDataPayload(
        laaReference,
        content.client(),
        content.provider(),
        content.opponents(),
        content.submittedAt(),
        content.usedDelegatedFunctions(),
        content.categoryOfLaw(),
        content.matterType(),
        content.categoryOfLawCode(),
        content.matterTypeCode(),
        content.proceedings(),
        null,
        AutoGrantedState.PENDING,
        Map.of(),
        null,
        null,
        null,
        List.of(),
        Map.of());
  }

  /**
   * Creates an application-data payload from the details parsed from an application command.
   *
   * @param details the parsed application creation details
   * @return the sensitive data payload to persist
   */
  public static ApplicationDataPayload from(ApplicationCreationDetails details) {
    return new ApplicationDataPayload(
        details.laaReference(),
        details.client(),
        details.provider(),
        details.opponents(),
        details.submittedAt(),
        details.usedDelegatedFunctions(),
        details.categoryOfLaw(),
        details.matterType(),
        details.categoryOfLawCode(),
        details.matterTypeCode(),
        details.proceedings(),
        null,
        AutoGrantedState.PENDING,
        Map.of(),
        null,
        null,
        null,
        List.of(),
        Map.of());
  }

  /** Returns a complete new data version containing the supplied decision state. */
  public ApplicationDataPayload withDecision(
      String newOverallDecision,
      AutoGrantedState newAutoGranted,
      Map<UUID, ApplicationMeritsDecision> newMeritsDecisions,
      Map<String, Object> newCertificate,
      String newDecisionEventDescription) {
    return new ApplicationDataPayload(
        laaReference,
        client,
        provider,
        opponents,
        submittedAt,
        usedDelegatedFunctions,
        categoryOfLaw,
        matterType,
        categoryOfLawCode,
        matterTypeCode,
        proceedings,
        newOverallDecision,
        newAutoGranted,
        Map.copyOf(newMeritsDecisions),
        newCertificate == null ? null : Map.copyOf(newCertificate),
        newDecisionEventDescription,
        assignmentEventDescription,
        notes,
        documentFilenames);
  }

  /** Returns a complete new data version containing assignment audit details. */
  public ApplicationDataPayload withAssignment(String newAssignmentEventDescription) {
    return new ApplicationDataPayload(
        laaReference,
        client,
        provider,
        opponents,
        submittedAt,
        usedDelegatedFunctions,
        categoryOfLaw,
        matterType,
        categoryOfLawCode,
        matterTypeCode,
        proceedings,
        overallDecision,
        autoGranted,
        meritsDecisions,
        certificate,
        decisionEventDescription,
        newAssignmentEventDescription,
        notes,
        documentFilenames);
  }

  /** Returns a complete new data version marked as requiring manual assessment. */
  public ApplicationDataPayload withManualAssessmentRequired() {
    return new ApplicationDataPayload(
        laaReference,
        client,
        provider,
        opponents,
        submittedAt,
        usedDelegatedFunctions,
        categoryOfLaw,
        matterType,
        categoryOfLawCode,
        matterTypeCode,
        proceedings,
        overallDecision,
        AutoGrantedState.MANUAL,
        meritsDecisions,
        certificate,
        decisionEventDescription,
        assignmentEventDescription,
        notes,
        documentFilenames);
  }

  /** Returns a complete new data version containing replacement Application content. */
  public ApplicationDataPayload withApplicationUpdate(
      ApplicationClient newClient,
      ApplicationProvider newProvider,
      List<Opponent> newOpponents,
      Instant newSubmittedAt,
      Boolean newUsedDelegatedFunctions,
      String newCategoryOfLaw,
      String newMatterType,
      String newCategoryOfLawCode,
      String newMatterTypeCode,
      List<Proceeding> newProceedings,
      boolean resetAssessment) {
    return new ApplicationDataPayload(
        laaReference,
        newClient,
        newProvider,
        newOpponents,
        newSubmittedAt,
        newUsedDelegatedFunctions,
        newCategoryOfLaw,
        newMatterType,
        newCategoryOfLawCode,
        newMatterTypeCode,
        List.copyOf(newProceedings),
        resetAssessment ? null : overallDecision,
        resetAssessment ? AutoGrantedState.PENDING : autoGranted,
        resetAssessment ? Map.of() : meritsDecisions,
        resetAssessment ? null : certificate,
        resetAssessment ? null : decisionEventDescription,
        assignmentEventDescription,
        notes,
        documentFilenames);
  }

  /** Returns a complete new data version with the given note appended. */
  public ApplicationDataPayload withNote(String noteText, Instant createdAt) {
    List<ApplicationNote> updated = new ArrayList<>(notes);
    updated.add(new ApplicationNote(noteText, createdAt));
    return new ApplicationDataPayload(
        laaReference,
        client,
        provider,
        opponents,
        submittedAt,
        usedDelegatedFunctions,
        categoryOfLaw,
        matterType,
        categoryOfLawCode,
        matterTypeCode,
        proceedings,
        overallDecision,
        autoGranted,
        meritsDecisions,
        certificate,
        decisionEventDescription,
        assignmentEventDescription,
        List.copyOf(updated),
        documentFilenames);
  }

  /** Returns a complete new data version with the supplied certificate object. */
  public ApplicationDataPayload withCertificate(@Nullable Map<String, Object> newCertificate) {
    return new ApplicationDataPayload(
        laaReference,
        client,
        provider,
        opponents,
        submittedAt,
        usedDelegatedFunctions,
        categoryOfLaw,
        matterType,
        categoryOfLawCode,
        matterTypeCode,
        proceedings,
        overallDecision,
        autoGranted,
        meritsDecisions,
        newCertificate == null
            ? null
            : Collections.unmodifiableMap(new LinkedHashMap<>(newCertificate)),
        decisionEventDescription,
        assignmentEventDescription,
        notes,
        documentFilenames);
  }

  /** Returns a complete new data version containing the original document filename. */
  public ApplicationDataPayload withDocumentFilename(UUID documentId, String originalFilename) {
    Map<UUID, String> updated = new HashMap<>(documentFilenames);
    updated.put(documentId, originalFilename);
    return new ApplicationDataPayload(
        laaReference,
        client,
        provider,
        opponents,
        submittedAt,
        usedDelegatedFunctions,
        categoryOfLaw,
        matterType,
        categoryOfLawCode,
        matterTypeCode,
        proceedings,
        overallDecision,
        autoGranted,
        meritsDecisions,
        certificate,
        decisionEventDescription,
        assignmentEventDescription,
        notes,
        updated);
  }
}
