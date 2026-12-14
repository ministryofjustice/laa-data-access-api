package uk.gov.justice.laa.dstew.access.controller.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.assertj.core.groups.Tuple;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.MethodSource;
import org.junit.jupiter.params.provider.NullAndEmptySource;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.DisbursementInformation;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.ExpertFeeInformation;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.data.PriorAuthorityDataPayload;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.decision.ApportionmentInformation;
import uk.gov.justice.laa.dstew.access.content.priorauthority.Apportionment;
import uk.gov.justice.laa.dstew.access.content.priorauthority.BillingType;
import uk.gov.justice.laa.dstew.access.content.priorauthority.CounselDetails;
import uk.gov.justice.laa.dstew.access.content.priorauthority.CounselType;
import uk.gov.justice.laa.dstew.access.content.priorauthority.DisbursementDetails;
import uk.gov.justice.laa.dstew.access.content.priorauthority.ExpertCosts;
import uk.gov.justice.laa.dstew.access.content.priorauthority.ExpertDetails;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityResult;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityType;
import uk.gov.justice.laa.dstew.access.content.priorauthority.TimeRequested;
import uk.gov.justice.laa.dstew.access.document.DocumentMetadata;
import uk.gov.justice.laa.dstew.access.model.DocumentType;
import uk.gov.justice.laa.dstew.access.model.PriorAuthorityResponse;

class GetPriorAuthorityResponseMapperTest {

  private final GetPriorAuthorityResponseMapper mapper = new GetPriorAuthorityResponseMapper();

  @ParameterizedTest
  @EnumSource(DocumentType.class)
  void givenDocumentType_whenMapped_thenUsesSharedApiEnum(DocumentType documentType) {
    var result = documentResult(documentType.getValue());

    assertThat(mapper.toResponse(result).getUploadedDocuments())
        .singleElement()
        .satisfies(response -> assertThat(response.getDocumentType()).isEqualTo(documentType));
  }

  @Test
  void givenUnknownHistoricalDocumentType_whenMapped_thenRejectsWithoutCoercion() {
    assertThatThrownBy(() -> mapper.toResponse(documentResult("UNKNOWN_HISTORICAL_TYPE")))
        .isInstanceOf(IllegalArgumentException.class)
        .hasMessageContaining("UNKNOWN_HISTORICAL_TYPE");
  }

  private PriorAuthorityResult documentResult(String documentType) {
    return PriorAuthorityResult.builder()
        .uploadedDocuments(
            List.of(
                new DocumentMetadata(
                    UUID.randomUUID(),
                    documentType,
                    Instant.EPOCH,
                    1L,
                    "application/pdf",
                    null,
                    null,
                    false)))
        .build();
  }

  @Test
  void givenExpertResult_whenMapped_thenConvertsUseCaseTypesToGeneratedApiTypes() {
    UUID priorAuthorityId = UUID.randomUUID();
    UUID applicationId = UUID.randomUUID();
    Instant submittedAt = Instant.parse("2026-09-11T10:00:00.123456789Z");
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .priorAuthorityId(priorAuthorityId)
            .applicationId(applicationId)
            .officeCode("1A001B")
            .justification("Expert is required")
            .status("SUBMITTED")
            .submittedAt(submittedAt)
            .decisionDetails(
                new PriorAuthorityDataPayload.DecisionDetails(
                    "GRANTED", "Decision recorded", null, null, null, null, null))
            .priorAuthorityType(PriorAuthorityType.EXPERT)
            .expertDetails(
                new ExpertDetails(
                    "PSYCHIATRIST",
                    "Jane Doe",
                    "AB1 2CD",
                    new ExpertCosts(
                        BillingType.HOURLY,
                        BigDecimal.valueOf(150),
                        new TimeRequested(2, 30),
                        BigDecimal.valueOf(300),
                        true,
                        new Apportionment(2, BigDecimal.valueOf(150)))))
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
    assertThat(response.getApplicationId()).isEqualTo(applicationId);
    assertThat(response.getOfficeCode()).isEqualTo("1A001B");
    assertThat(response.getSubmittedAt()).isEqualTo(submittedAt.atOffset(ZoneOffset.UTC));
    assertThat(response.getPriorAuthorityType().getValue()).isEqualTo("EXPERT");
    assertThat(response.getStatus()).isEqualTo(PriorAuthorityResponse.StatusEnum.SUBMITTED);
    assertThat(response.getDecision().getValue()).isEqualTo("GRANTED");
    assertThat(response.getDecisionJustification()).isEqualTo("Decision recorded");
    assertThat(response.getExpertDetails().getExpertCosts().getBillingType().getValue())
        .isEqualTo("HOURLY");
    assertThat(response.getExpertDetails().getExpertCosts().getHourlyRate())
        .isEqualByComparingTo(BigDecimal.valueOf(150.0));
    assertThat(response.getExpertDetails().getExpertCosts().getTimeRequested().getHours())
        .isEqualTo(2);
    assertThat(response.getExpertDetails().getExpertCosts().getTimeRequested().getMinutes())
        .isEqualTo(30);
    assertThat(
            response.getExpertDetails().getExpertCosts().getApportionment().getClientShareAmount())
        .isEqualByComparingTo(BigDecimal.valueOf(150.0));
  }

  @Test
  void givenAssignmentVersion_whenMapped_thenReturnsItAsAssignmentVersion() {
    UUID caseworkerId = UUID.randomUUID();
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .caseworkerId(caseworkerId)
            .assignmentVersion(3L)
            .build();

    assertThat(mapper.toResponse(result).getAssignmentVersion()).isEqualTo(3L);
    assertThat(mapper.toResponse(result).getAssignedTo()).isEqualTo(caseworkerId);
  }

  @Test
  void givenDataVersion_whenMapped_thenReturnsItAsVersion() {
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .dataVersion(2L)
            .build();

    assertThat(mapper.toResponse(result).getVersion()).isEqualTo(2L);
  }

  @Test
  void givenCounselAndDisbursementResults_whenMapped_thenMapsTheirDetails() {
    PriorAuthorityResult counsel =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("Counsel is required")
            .status("SUBMITTED")
            .priorAuthorityType(PriorAuthorityType.COUNSEL)
            .counselDetails(new CounselDetails(CounselType.TWO_JUNIOR_COUNSEL))
            .build();
    PriorAuthorityResult disbursement =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("Travel is required")
            .status("SUBMITTED")
            .priorAuthorityType(PriorAuthorityType.DISBURSEMENT)
            .disbursementDetails(new DisbursementDetails("Travel", BigDecimal.TEN))
            .build();

    var counselResponse = mapper.toResponse(counsel);
    var disbursementResponse = mapper.toResponse(disbursement);

    assertThat(counselResponse.getCounselDetails().getCounselType().getValue())
        .isEqualTo("TWO_JUNIOR_COUNSEL");
    assertThat(disbursementResponse.getDisbursementDetails().getDisbursementAmount())
        .isEqualByComparingTo(BigDecimal.valueOf(10.0));
  }

  @Test
  void givenResultWithOptionalValuesAbsent_whenMapped_thenLeavesApiValuesNull() {
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("")
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getPriorAuthorityType()).isNull();
    assertThat(response.getAssignedTo()).isNull();
    assertThat(response.getSubmittedAt()).isNull();
    assertThat(response.getExpertDetails()).isNull();
    assertThat(response.getCounselDetails()).isNull();
    assertThat(response.getDisbursementDetails()).isNull();
  }

  @Test
  void givenResultWithBlankOrInvalidDecisionAndNullStatus_whenMapped_thenLeavesThoseValuesNull() {
    PriorAuthorityResult blankDecisionResult =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .decisionDetails(
                new PriorAuthorityDataPayload.DecisionDetails(
                    "   ", null, null, null, null, null, null))
            .build();
    PriorAuthorityResult invalidDecisionResult =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .status("SUBMITTED")
            .decisionDetails(
                new PriorAuthorityDataPayload.DecisionDetails(
                    "NOT_A_REAL_DECISION", null, null, null, null, null, null))
            .build();

    var blankResponse = mapper.toResponse(blankDecisionResult);
    var invalidResponse = mapper.toResponse(invalidDecisionResult);

    assertThat(blankResponse.getStatus()).isNull();
    assertThat(blankResponse.getDecision()).isNull();
    assertThat(invalidResponse.getDecision()).isNull();
  }

  @Test
  void givenDecisionDetailsAndDocumentsWithNullType_whenMapped_thenMapsNestedFields() {
    Instant decisionDate = Instant.parse("2026-09-08T12:00:00Z");
    UUID documentId = UUID.randomUUID();
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("justification")
            .status("DECIDED")
            .decisionDetails(
                new PriorAuthorityDataPayload.DecisionDetails(
                    "GRANTED",
                    "Decision recorded",
                    BigDecimal.valueOf(99.99),
                    decisionDate,
                    ExpertFeeInformation.builder()
                        .grantedFixedRateAmount(BigDecimal.valueOf(250))
                        .grantedHourlyRateAmount(BigDecimal.valueOf(175))
                        .grantedTime(new TimeRequested(3, 15))
                        .grantedTotalAmount(BigDecimal.valueOf(568.75))
                        .build(),
                    DisbursementInformation.builder().grantedAmount(BigDecimal.valueOf(50)).build(),
                    ApportionmentInformation.builder()
                        .grantedClientShareAmount(BigDecimal.valueOf(25))
                        .build()))
            .uploadedDocuments(
                List.of(
                    new DocumentMetadata(
                        documentId,
                        null,
                        null,
                        42L,
                        "application/pdf",
                        "checksum",
                        "CIVIL_APPLY",
                        false)))
            .documentFilenames(Map.of(documentId, "evidence.pdf"))
            .expertDetails(
                new ExpertDetails(
                    "PSYCHIATRIST",
                    "Jane Doe",
                    "AB1 2CD",
                    new ExpertCosts(
                        BillingType.HOURLY,
                        BigDecimal.valueOf(150),
                        new TimeRequested(2, 30),
                        BigDecimal.valueOf(300),
                        true,
                        new Apportionment(2, BigDecimal.valueOf(150)))))
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getStatus()).isEqualTo(PriorAuthorityResponse.StatusEnum.DECIDED);
    assertThat(response.getDecision().getValue()).isEqualTo("GRANTED");
    assertThat(response.getDecisionDetails().getDecision().getValue()).isEqualTo("GRANTED");
    assertThat(response.getDecisionDetails().getDecisionJustification())
        .isEqualTo("Decision recorded");
    assertThat(response.getDecisionDetails().getAmountGranted()).isEqualByComparingTo("99.99");
    assertThat(response.getDecisionDetails().getDateGranted())
        .isEqualTo(decisionDate.atOffset(ZoneOffset.UTC));
    assertThat(response.getDecisionDetails().getExpert().getGrantedFixedRateAmount())
        .isEqualByComparingTo("250");
    assertThat(response.getDecisionDetails().getExpert().getGrantedHourlyRateAmount())
        .isEqualByComparingTo("175");
    assertThat(response.getDecisionDetails().getExpert().getGrantedTime().getHours()).isEqualTo(3);
    assertThat(response.getDecisionDetails().getExpert().getGrantedTime().getMinutes())
        .isEqualTo(15);
    assertThat(response.getDecisionDetails().getExpert().getGrantedTotalAmount())
        .isEqualByComparingTo("568.75");
    assertThat(response.getExpertDetails().getExpertCosts().getTotalAmount())
        .isEqualByComparingTo("300");
    assertThat(response.getExpertDetails().getExpertCosts().getTimeRequested().getHours())
        .isEqualTo(2);
    assertThat(response.getExpertDetails().getExpertCosts().getTimeRequested().getMinutes())
        .isEqualTo(30);
    assertThat(response.getDecisionDetails().getDisbursement().getGrantedAmount())
        .isEqualByComparingTo("50");
    assertThat(response.getDecisionDetails().getApportionment().getGrantedClientShareAmount())
        .isEqualByComparingTo("25");
    assertThat(response.getUploadedDocuments()).hasSize(1);
    assertThat(response.getUploadedDocuments().getFirst().getDocumentType()).isNull();
    assertThat(response.getUploadedDocuments().getFirst().getUploadedAt()).isNull();
  }

  @Test
  void givenDecisionWithoutTimeOverride_whenMapped_thenGrantedTimeIsNull() {
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .decisionDetails(
                new PriorAuthorityDataPayload.DecisionDetails(
                    "GRANTED",
                    "Decision recorded",
                    null,
                    null,
                    ExpertFeeInformation.builder().grantedHourlyRateAmount(BigDecimal.TEN).build(),
                    null,
                    null))
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getDecisionDetails().getExpert().getGrantedTime()).isNull();
    assertThat(response.getDecisionDetails().getExpert().getGrantedTotalAmount()).isNull();
  }

  @Test
  void givenDocumentsWithTheSameFilename_whenMapped_thenKeepsEachDocumentIdentifiable() {
    UUID firstDocumentId = UUID.randomUUID();
    UUID secondDocumentId = UUID.randomUUID();
    Instant firstUploadedAt = Instant.parse("2026-09-08T12:00:00Z");
    Instant secondUploadedAt = Instant.parse("2026-09-08T12:01:00Z");
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .uploadedDocuments(
                List.of(
                    new DocumentMetadata(
                        firstDocumentId,
                        "GATEWAY_EVIDENCE",
                        firstUploadedAt,
                        42L,
                        "application/pdf",
                        "first-checksum",
                        "CIVIL_APPLY",
                        false),
                    new DocumentMetadata(
                        secondDocumentId,
                        "GATEWAY_EVIDENCE",
                        secondUploadedAt,
                        84L,
                        "application/pdf",
                        "second-checksum",
                        "CIVIL_APPLY",
                        false)))
            .documentFilenames(
                Map.of(firstDocumentId, "evidence.pdf", secondDocumentId, "evidence.pdf"))
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getUploadedDocuments())
        .extracting("documentId")
        .containsExactly(firstDocumentId, secondDocumentId);
    assertThat(response.getUploadedDocuments())
        .extracting("fileName")
        .containsExactly("evidence.pdf", "evidence.pdf");
    assertThat(response.getUploadedDocuments())
        .extracting("uploadedAt")
        .containsExactly(
            firstUploadedAt.atOffset(ZoneOffset.UTC), secondUploadedAt.atOffset(ZoneOffset.UTC));
    assertThat(response.getUploadedDocuments())
        .extracting("documentType", "fileType", "mediaType", "size", "sourceService", "checksum")
        .containsExactly(
            org.assertj.core.groups.Tuple.tuple(
                DocumentType.GATEWAY_EVIDENCE,
                "PDF",
                "application/pdf",
                42L,
                "CIVIL_APPLY",
                "first-checksum"),
            org.assertj.core.groups.Tuple.tuple(
                DocumentType.GATEWAY_EVIDENCE,
                "PDF",
                "application/pdf",
                84L,
                "CIVIL_APPLY",
                "second-checksum"));
  }

  @Test
  void givenDecisionDetailsWithNullNestedValues_whenMapped_thenLeavesNestedDecisionValuesNull() {
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .status("DECIDED")
            .decisionDetails(
                new PriorAuthorityDataPayload.DecisionDetails(
                    null, null, null, null, null, null, null))
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getDecisionDetails()).isNotNull();
    assertThat(response.getDecisionDetails().getDecision()).isNull();
    assertThat(response.getDecisionDetails().getDecisionJustification()).isNull();
    assertThat(response.getDecisionDetails().getAmountGranted()).isNull();
    assertThat(response.getDecisionDetails().getDateGranted()).isNull();
    assertThat(response.getDecisionDetails().getExpert()).isNull();
    assertThat(response.getDecisionDetails().getDisbursement()).isNull();
    assertThat(response.getDecisionDetails().getApportionment()).isNull();
  }

  @Test
  void givenNullableNestedValues_whenMapped_thenLeavesTheirApiValuesNull() {
    PriorAuthorityResult expert =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("Expert is required")
            .status("SUBMITTED")
            .priorAuthorityType(PriorAuthorityType.EXPERT)
            .expertDetails(
                new ExpertDetails(
                    "PSYCHIATRIST",
                    "Jane Doe",
                    "AB1 2CD",
                    new ExpertCosts(null, null, null, null, null, null)))
            .build();
    PriorAuthorityResult counsel =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("Counsel is required")
            .status("SUBMITTED")
            .priorAuthorityType(PriorAuthorityType.COUNSEL)
            .counselDetails(new CounselDetails(null))
            .build();
    PriorAuthorityResult disbursement =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("Disbursement is required")
            .status("SUBMITTED")
            .priorAuthorityType(PriorAuthorityType.DISBURSEMENT)
            .disbursementDetails(new DisbursementDetails("Travel", null))
            .build();

    var expertResponse = mapper.toResponse(expert);
    var counselResponse = mapper.toResponse(counsel);
    var disbursementResponse = mapper.toResponse(disbursement);

    assertThat(expertResponse.getExpertDetails().getExpertCosts().getBillingType()).isNull();
    assertThat(expertResponse.getExpertDetails().getExpertCosts().getHourlyRate()).isNull();
    assertThat(expertResponse.getExpertDetails().getExpertCosts().getTimeRequested()).isNull();
    assertThat(expertResponse.getExpertDetails().getExpertCosts().getTotalAmount()).isNull();
    assertThat(expertResponse.getExpertDetails().getExpertCosts().getApportionment()).isNull();
    assertThat(counselResponse.getCounselDetails().getCounselType()).isNull();
    assertThat(disbursementResponse.getDisbursementDetails().getDisbursementAmount()).isNull();
  }

  @Test
  void givenUploadedDocuments_whenMapped_thenMapsDocumentFieldsAndUtcTimestamps() {
    Instant uploadedAt = Instant.parse("2026-09-08T12:30:00Z");
    UUID firstId = UUID.randomUUID();
    UUID secondId = UUID.randomUUID();
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .priorAuthorityId(UUID.randomUUID())
            .applicationId(UUID.randomUUID())
            .justification("justification")
            .status("DRAFT")
            .priorAuthorityType(PriorAuthorityType.EXPERT)
            .uploadedDocuments(
                List.of(
                    new DocumentMetadata(
                        firstId,
                        "GATEWAY_EVIDENCE",
                        uploadedAt,
                        12L,
                        "application/pdf",
                        "checksum-one",
                        "CIVIL_APPLY",
                        false),
                    new DocumentMetadata(
                        secondId,
                        "MERITS_REPORT",
                        null,
                        8L,
                        "application/pdf",
                        "checksum-two",
                        "CIVIL_DECIDE",
                        false)))
            .documentFilenames(Map.of(firstId, "a.pdf", secondId, "b.pdf"))
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getUploadedDocuments()).hasSize(2);
    assertThat(response.getUploadedDocuments().getFirst().getDocumentType())
        .isEqualTo(uk.gov.justice.laa.dstew.access.model.DocumentType.GATEWAY_EVIDENCE);
    assertThat(response.getUploadedDocuments().getFirst().getFileType()).isEqualTo("PDF");
    assertThat(response.getUploadedDocuments().getFirst().getFileName()).isEqualTo("a.pdf");
    assertThat(response.getUploadedDocuments().getFirst().getMediaType())
        .isEqualTo("application/pdf");
    assertThat(response.getUploadedDocuments().getFirst().getSize()).isEqualTo(12L);
    assertThat(response.getUploadedDocuments().getFirst().getSourceService())
        .isEqualTo("CIVIL_APPLY");
    assertThat(response.getUploadedDocuments().getFirst().getChecksum()).isEqualTo("checksum-one");
    assertThat(response.getUploadedDocuments().getFirst().getUploadedAt())
        .isEqualTo(uploadedAt.atOffset(ZoneOffset.UTC));
    assertThat(response.getUploadedDocuments().getLast().getUploadedAt()).isNull();
  }

  @Test
  void givenDeletedDocument_whenMapped_thenOmitsItAndKeepsUploadOrder() {
    UUID firstId = UUID.randomUUID();
    UUID deletedId = UUID.randomUUID();
    UUID lastId = UUID.randomUUID();
    Instant uploadedAt = Instant.parse("2026-09-08T12:30:00Z");
    PriorAuthorityResult result =
        PriorAuthorityResult.builder()
            .uploadedDocuments(
                List.of(
                    document(firstId, uploadedAt.plusSeconds(10), false),
                    document(deletedId, uploadedAt, true),
                    document(lastId, uploadedAt, false)))
            .documentFilenames(Map.of(firstId, "first.pdf", lastId, "last.pdf"))
            .build();

    var response = mapper.toResponse(result);

    assertThat(response.getUploadedDocuments())
        .extracting("documentId", "fileName")
        .containsExactly(Tuple.tuple(firstId, "first.pdf"), Tuple.tuple(lastId, "last.pdf"));
  }

  @ParameterizedTest
  @NullAndEmptySource
  @MethodSource("onlyDeletedDocuments")
  void givenNoActiveDocuments_whenMapped_thenReturnsEmptyList(List<DocumentMetadata> documents) {
    var result = PriorAuthorityResult.builder().uploadedDocuments(documents).build();
    assertThat(mapper.toResponse(result).getUploadedDocuments()).isEmpty();
  }

  private static Stream<List<DocumentMetadata>> onlyDeletedDocuments() {
    return Stream.of(
        List.of(document(UUID.randomUUID(), Instant.parse("2026-01-01T00:00:00Z"), true)));
  }

  private static DocumentMetadata document(UUID documentId, Instant uploadedAt, boolean deleted) {
    return new DocumentMetadata(
        documentId,
        "GATEWAY_EVIDENCE",
        uploadedAt,
        12L,
        "application/pdf",
        "checksum",
        "CIVIL_APPLY",
        deleted);
  }
}
