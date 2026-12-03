package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import uk.gov.justice.laa.dstew.access.command.application.priorauthority.CreatePriorAuthorityDraftCommand;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityContent;
import uk.gov.justice.laa.dstew.access.content.priorauthority.PriorAuthorityType;
import uk.gov.justice.laa.dstew.access.model.ApplicationLinkRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationLinkType;
import uk.gov.justice.laa.dstew.access.model.ApplicationResponse;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.DecisionStatus;
import uk.gov.justice.laa.dstew.access.model.EventHistoryRequest;
import uk.gov.justice.laa.dstew.access.model.MakeDecisionProceedingRequest;
import uk.gov.justice.laa.dstew.access.model.MakeDecisionRequest;
import uk.gov.justice.laa.dstew.access.model.ManualOutcomeRequest;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionDetailsRequest;
import uk.gov.justice.laa.dstew.access.model.MeritsDecisionStatus;
import uk.gov.justice.laa.dstew.access.model.PriorAuthoritySummary;
import uk.gov.justice.laa.dstew.access.model.WorkListAssignRequest;
import uk.gov.justice.laa.dstew.access.query.application.listindex.ApplicationListIndexReadRepository;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.security.SecurityHelper;
import uk.gov.justice.laa.dstew.access.testsupport.InMemoryEventContentStoreConfig;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

/**
 * Verifies an Application's detail view shows relations recorded by other aggregates as soon as the
 * command commits, with the projections that used to supply them stopped: prior authorities and
 * group membership come from the Application's lifecycle stream, written in the appending
 * transaction, and the group from its aggregate.
 */
@SpringBootTest(
    classes = DataAccessServiceAxonApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.flyway.enabled=false",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.jpa.properties.hibernate.default_schema=PUBLIC",
      "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
      "spring.datasource.url=jdbc:h2:mem:axon-lifecycle-relations;DB_CLOSE_DELAY=-1"
    })
@AutoConfigureTestRestTemplate
@Import({TestJwtDecoderConfig.class, InMemoryEventContentStoreConfig.class})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class ApplicationLifecycleRelationsInMemoryTest {

  private static final AuthenticatedCaller CALLER =
      new AuthenticatedCaller(
          Optional.empty(), Set.of(SecurityHelper.ACCESS_AS_USER), Set.of(), Set.of());

  @Autowired private TestRestTemplate restTemplate;
  @Autowired private AxonConfiguration axonConfiguration;
  @Autowired private CommandGateway commandGateway;
  @Autowired private ApplicationListIndexReadRepository listIndexRepository;

  @Test
  void givenStoppedProjections_whenRelationsChange_thenDetailShowsThemAtOnce() {
    UUID granted = create();
    UUID lead = create();
    UUID member = create();
    grant(granted);
    await()
        .atMost(Duration.ofSeconds(5))
        .until(() -> listIndexRepository.findAllById(List.of(lead, member)).size() == 2);
    List.of(
            "application-projection",
            "prior-authority-projection",
            "linked-application-group-projection")
        .forEach(name -> processor(name).shutdown().join());

    UUID priorAuthorityId = UUID.randomUUID();
    commandGateway.sendAndWait(
        new CreatePriorAuthorityDraftCommand(
            priorAuthorityId,
            granted,
            new PriorAuthorityContent(PriorAuthorityType.EXPERT, "Need review", null, null, null),
            1,
            "PriorAuthority.json",
            Instant.now(),
            CALLER));
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/applications/" + lead + "/link",
                    new HttpEntity<>(
                        new ApplicationLinkRequest()
                            .applicationId(member)
                            .linkType(ApplicationLinkType.FAMILY),
                        headers()),
                    Void.class)
                .getStatusCode()
                .is2xxSuccessful())
        .isTrue();

    assertThat(detail(granted).getPriorAuthorities())
        .singleElement()
        .satisfies(
            priorAuthority -> {
              assertThat(priorAuthority.getPriorAuthorityId()).isEqualTo(priorAuthorityId);
              assertThat(priorAuthority.getStatus())
                  .isEqualTo(PriorAuthoritySummary.StatusEnum.DRAFT);
            });
    ApplicationResponse source = detail(lead);
    ApplicationResponse target = detail(member);
    assertThat(source.getLinkedGroupVersion())
        .isNotNull()
        .isEqualTo(target.getLinkedGroupVersion());
    assertThat(List.of(source.getIsLead(), target.getIsLead()))
        .containsExactlyInAnyOrder(true, false);
    assertThat(source.getLinkedApplications())
        .anySatisfy(summary -> assertThat(summary.getApplicationId()).isEqualTo(member));
    assertThat(target.getLinkedApplications())
        .anySatisfy(summary -> assertThat(summary.getApplicationId()).isEqualTo(lead));
  }

  private UUID create() {
    UUID applicationId = UUID.randomUUID();
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/applications",
                    new HttpEntity<>(
                        validCreateApplicationRequest(applicationId, UUID.randomUUID()), headers()),
                    Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.CREATED);
    return applicationId;
  }

  private void grant(UUID applicationId) {
    UUID proceedingId = detail(applicationId).getProceedings().getFirst().getProceedingId();
    assertThat(
            restTemplate
                .exchange(
                    "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
                    HttpMethod.PATCH,
                    new HttpEntity<>(new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), headers()),
                    Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(
                        restTemplate
                            .exchange(
                                "/api/v0/work-list/" + applicationId + "/assign",
                                HttpMethod.POST,
                                new HttpEntity<>(new WorkListAssignRequest(0L), headers()),
                                Void.class)
                            .getStatusCode())
                    .isEqualTo(HttpStatus.OK));
    MakeDecisionRequest decision =
        MakeDecisionRequest.builder()
            .applicationVersion(1L)
            .overallDecision(DecisionStatus.GRANTED)
            .certificate(
                Map.of(
                    "certificateNumber", "AUTO-2099",
                    "issueDate", "2026-08-04",
                    "validUntil", "2027-08-04"))
            .eventHistory(
                EventHistoryRequest.builder().eventDescription("Decision recorded").build())
            .proceedings(
                List.of(
                    MakeDecisionProceedingRequest.builder()
                        .proceedingId(proceedingId)
                        .meritsDecision(
                            MeritsDecisionDetailsRequest.builder()
                                .decision(MeritsDecisionStatus.GRANTED)
                                .justification("Granted")
                                .build())
                        .build()))
            .build();
    assertThat(
            restTemplate
                .exchange(
                    "/api/v0/applications/" + applicationId + "/decision",
                    HttpMethod.PATCH,
                    new HttpEntity<>(decision, headers()),
                    Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.NO_CONTENT);
  }

  private ApplicationResponse detail(UUID applicationId) {
    var response =
        restTemplate.exchange(
            "/api/v0/applications/" + applicationId,
            HttpMethod.GET,
            new HttpEntity<>(headers()),
            ApplicationResponse.class);
    assertThat(response.getStatusCode()).isEqualTo(HttpStatus.OK);
    return response.getBody();
  }

  private StreamingEventProcessor processor(String name) {
    return axonConfiguration.getComponents(StreamingEventProcessor.class).get(name);
  }

  private static HttpHeaders headers() {
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);
    return headers;
  }
}
