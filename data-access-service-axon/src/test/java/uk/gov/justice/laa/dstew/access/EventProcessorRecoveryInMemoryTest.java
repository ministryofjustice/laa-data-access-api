package uk.gov.justice.laa.dstew.access;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static uk.gov.justice.laa.dstew.access.testutils.ApplicationCreateRequestFixture.validCreateApplicationRequest;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.axonframework.common.configuration.AxonConfiguration;
import org.axonframework.eventsourcing.eventstore.EventStore;
import org.axonframework.extension.spring.config.EventProcessorDefinition;
import org.axonframework.messaging.commandhandling.gateway.CommandGateway;
import org.axonframework.messaging.core.MessageType;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.eventhandling.GenericEventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.axonframework.messaging.eventhandling.processing.errorhandling.PropagatingErrorHandler;
import org.axonframework.messaging.eventhandling.processing.streaming.StreamingEventProcessor;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.resttestclient.TestRestTemplate;
import org.springframework.boot.resttestclient.autoconfigure.AutoConfigureTestRestTemplate;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.test.annotation.DirtiesContext;
import uk.gov.justice.laa.dstew.access.command.EventTypes;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentDeleteCommand;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentTypeUpdateCommand;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationDocumentUploadCommand;
import uk.gov.justice.laa.dstew.access.command.application.draft.SubmitApplicationDraftCommand;
import uk.gov.justice.laa.dstew.access.eventcontent.EventContentSeparator;
import uk.gov.justice.laa.dstew.access.eventcontent.EventJson;
import uk.gov.justice.laa.dstew.access.eventcontent.RetainedField;
import uk.gov.justice.laa.dstew.access.model.ApplicationCreateRequest;
import uk.gov.justice.laa.dstew.access.model.ApplicationResponse;
import uk.gov.justice.laa.dstew.access.model.AutoGrantOutcome;
import uk.gov.justice.laa.dstew.access.model.CreateApplicationDraftRequest;
import uk.gov.justice.laa.dstew.access.model.DocumentType;
import uk.gov.justice.laa.dstew.access.model.ManualOutcomeRequest;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationReadRepository;
import uk.gov.justice.laa.dstew.access.query.application.linkedgroup.LinkedApplicationGroupReadRepository;
import uk.gov.justice.laa.dstew.access.query.lifecycle.LifecycleStreamRepository;
import uk.gov.justice.laa.dstew.access.security.AuthenticatedCaller;
import uk.gov.justice.laa.dstew.access.testsupport.InMemoryEventContentStoreConfig;
import uk.gov.justice.laa.dstew.access.testsupport.TestJwtDecoderConfig;

/** Verifies replay and transient-failure recovery using real tracking event processors. */
@SpringBootTest(
    classes = DataAccessServiceAxonApplication.class,
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
      "spring.flyway.enabled=false",
      "spring.jpa.hibernate.ddl-auto=create-drop",
      "spring.jpa.properties.hibernate.default_schema=PUBLIC",
      "spring.jpa.database-platform=org.hibernate.dialect.H2Dialect",
      "spring.datasource.url=jdbc:h2:mem:axon-recovery;DB_CLOSE_DELAY=-1"
    })
@AutoConfigureTestRestTemplate
@Import({
  EventProcessorRecoveryInMemoryTest.RecoveryConfig.class,
  TestJwtDecoderConfig.class,
  InMemoryEventContentStoreConfig.class
})
@DirtiesContext(classMode = DirtiesContext.ClassMode.AFTER_CLASS)
class EventProcessorRecoveryInMemoryTest {

  @Autowired private TestRestTemplate restTemplate;
  @Autowired private AxonConfiguration axonConfiguration;
  @Autowired private EventStore eventStore;
  @Autowired private CommandGateway commandGateway;
  @Autowired private ApplicationReadRepository applicationReadRepository;
  @Autowired private LifecycleStreamRepository lifecycleStreamRepository;
  @Autowired private LinkedApplicationGroupReadRepository groupReadRepository;
  @Autowired private FailOnceProjection failOnceProjection;
  @Autowired private PermanentlyFailingProjection permanentlyFailingProjection;

  @Test
  void givenDeletedProjections_whenProcessorsReset_thenReplayRebuildsApplicationReadModels() {
    UUID applicationId = UUID.randomUUID();
    ApplicationCreateRequest request =
        validCreateApplicationRequest(applicationId, UUID.randomUUID());
    var draft =
        new CreateApplicationDraftRequest()
            .id(applicationId)
            .status(request.getStatus())
            .laaReference(request.getLaaReference())
            .applicationContent(request.getApplicationContent());
    HttpHeaders headers = new HttpHeaders();
    headers.set("X-Service-Name", "CIVIL_APPLY");
    headers.set("X-Schema-Version", "1");
    headers.setBearerAuth(TestJwtDecoderConfig.BEARER_TOKEN);
    assertThat(
            restTemplate
                .postForEntity(
                    "/api/v0/application-drafts", new HttpEntity<>(draft, headers), Void.class)
                .getStatusCode())
        .isEqualTo(HttpStatus.CREATED);
    var caller =
        new AuthenticatedCaller(Optional.empty(), Set.of("access_as_user"), Set.of(), Set.of());
    UUID documentId = UUID.randomUUID();
    commandGateway.sendAndWait(
        new ApplicationDocumentUploadCommand(
            applicationId,
            documentId,
            "GATEWAY_EVIDENCE",
            Instant.now(),
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            "client-report.pdf",
            caller));
    UUID removedId = UUID.randomUUID();
    commandGateway.sendAndWait(
        new ApplicationDocumentUploadCommand(
            applicationId,
            removedId,
            "GATEWAY_EVIDENCE",
            Instant.now(),
            12L,
            "application/pdf",
            "checksum",
            "CIVIL_APPLY",
            "removed.PDF",
            caller));
    commandGateway.sendAndWait(
        new ApplicationDocumentTypeUpdateCommand(
            applicationId, documentId, "MERITS_REPORT", Instant.now(), caller));
    commandGateway.sendAndWait(
        new ApplicationDocumentDeleteCommand(applicationId, removedId, Instant.now(), caller));
    commandGateway.sendAndWait(new SubmitApplicationDraftCommand(applicationId, Instant.now()));
    await()
        .atMost(Duration.ofSeconds(5))
        .until(
            () ->
                applicationReadRepository.existsById(applicationId)
                    && lifecycleStreamRepository
                            .findAllByGenesisIdOrderByOccurredAtAscIdAsc(applicationId)
                            .size()
                        > 0
                    && groupReadRepository.count() == 0);

    assertThat(
            restTemplate
                .exchange(
                    "/api/v0/applications/" + applicationId + "/auto-grant-outcome",
                    HttpMethod.PATCH,
                    new HttpEntity<>(new ManualOutcomeRequest(AutoGrantOutcome.MANUAL), headers),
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
                                "/api/v0/applications/" + applicationId,
                                HttpMethod.GET,
                                new HttpEntity<>(headers),
                                ApplicationResponse.class)
                            .getBody()
                            .getAutoGranted())
                    .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL));

    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(
                        restTemplate
                            .exchange(
                                "/api/v0/applications/" + applicationId,
                                HttpMethod.GET,
                                new HttpEntity<>(headers),
                                ApplicationResponse.class)
                            .getBody()
                            .getUploadedDocuments())
                    .singleElement()
                    .satisfies(
                        document -> {
                          assertThat(document.getDocumentId()).isEqualTo(documentId);
                          assertThat(document.getFileName()).isEqualTo("client-report.pdf");
                          assertThat(document.getDocumentType())
                              .isEqualTo(DocumentType.MERITS_REPORT);
                        }));

    // Wait for all lifecycle events before resetting the independently projected stream.
    final int pointers = 7;
    await()
        .atMost(Duration.ofSeconds(5))
        .until(
            () ->
                lifecycleStreamRepository
                        .findAllByGenesisIdOrderByOccurredAtAscIdAsc(applicationId)
                        .size()
                    == pointers);
    var processors =
        List.of(
            processor("application-projection"),
            processor("lifecycle-stream"),
            processor("linked-application-group-projection"));
    processors.forEach(processor -> processor.shutdown().join());
    applicationReadRepository.deleteAllInBatch();
    lifecycleStreamRepository.deleteAllInBatch();
    groupReadRepository.deleteAllInBatch();
    assertThat(applicationReadRepository.existsById(applicationId)).isFalse();
    assertThat(lifecycleStreamRepository.count()).isZero();
    assertThat(groupReadRepository.count()).isZero();

    processors.forEach(processor -> processor.resetTokens().join());
    processors.forEach(processor -> processor.start().join());

    await()
        .atMost(Duration.ofSeconds(5))
        .until(
            () ->
                applicationReadRepository.existsById(applicationId)
                    && lifecycleStreamRepository
                            .findAllByGenesisIdOrderByOccurredAtAscIdAsc(applicationId)
                            .size()
                        == pointers
                    && groupReadRepository.count() == 0);
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () ->
                assertThat(
                        restTemplate
                            .exchange(
                                "/api/v0/applications/" + applicationId,
                                HttpMethod.GET,
                                new HttpEntity<>(headers),
                                ApplicationResponse.class)
                            .getBody()
                            .getAutoGranted())
                    .isEqualTo(uk.gov.justice.laa.dstew.access.model.AutoGranted.MANUAL));
    await()
        .atMost(Duration.ofSeconds(5))
        .untilAsserted(
            () -> {
              ApplicationResponse replayed =
                  restTemplate
                      .exchange(
                          "/api/v0/applications/" + applicationId,
                          HttpMethod.GET,
                          new HttpEntity<>(headers),
                          ApplicationResponse.class)
                      .getBody();
              assertThat(replayed.getUploadedDocuments())
                  .singleElement()
                  .satisfies(
                      document -> {
                        assertThat(document.getDocumentId()).isEqualTo(documentId);
                        assertThat(document.getFileName()).isEqualTo("client-report.pdf");
                        assertThat(document.getDocumentType())
                            .isEqualTo(DocumentType.MERITS_REPORT);
                      });
              assertThat(replayed.getVersion()).isEqualTo(1L);
            });
    assertThat(processors)
        .allSatisfy(
            processor -> {
              assertThat(processor.isRunning()).isTrue();
              assertThat(processor.isError()).isFalse();
            });
  }

  @Test
  void givenTransientHandlerFailure_whenEventRetried_thenProcessorRecoversWithoutEventLoss() {
    UUID eventId = UUID.randomUUID();

    eventStore
        .publish(
            null,
            new GenericEventMessage(
                new MessageType(RecoveryTestEvent.class), new RecoveryTestEvent(eventId)))
        .join();

    await()
        .atMost(Duration.ofSeconds(10))
        .untilAsserted(
            () -> {
              assertThat(failOnceProjection.attempts()).isGreaterThanOrEqualTo(2);
              assertThat(failOnceProjection.successfulEventId()).isEqualTo(eventId);
            });
    StreamingEventProcessor processor = processor("recovering-projection");
    assertThat(processor.isRunning()).isTrue();
    assertThat(processor.isError()).isFalse();
  }

  @Test
  void givenPermanentHandlerFailure_whenLaterEventPublished_thenTokenDoesNotAdvancePastFailure() {
    UUID failedEventId = UUID.randomUUID();
    UUID laterEventId = UUID.randomUUID();

    eventStore
        .publish(
            null,
            new GenericEventMessage(
                new MessageType(PermanentFailureTestEvent.class),
                new PermanentFailureTestEvent(failedEventId)),
            new GenericEventMessage(
                new MessageType(EventAfterPermanentFailure.class),
                new EventAfterPermanentFailure(laterEventId)))
        .join();

    await()
        .atMost(Duration.ofSeconds(10))
        .until(() -> permanentlyFailingProjection.attempts() >= 2);
    assertThat(permanentlyFailingProjection.successfulEventId()).isNull();
    processor("permanently-failing-projection").shutdown().join();
  }

  private StreamingEventProcessor processor(String name) {
    StreamingEventProcessor processor =
        axonConfiguration.getComponents(StreamingEventProcessor.class).get(name);
    if (processor == null) {
      throw new AssertionError("Missing streaming processor: " + name);
    }
    return processor;
  }

  record RecoveryTestEvent(@RetainedField UUID eventId) {}

  record PermanentFailureTestEvent(@RetainedField UUID eventId) {}

  record EventAfterPermanentFailure(@RetainedField UUID eventId) {}

  @Namespace("recovering-projection")
  static class FailOnceProjection {

    private final AtomicInteger attempts = new AtomicInteger();
    private volatile UUID successfulEventId;

    @EventHandler
    public void on(RecoveryTestEvent event) {
      if (attempts.incrementAndGet() == 1) {
        throw new IllegalStateException("Transient projection failure");
      }
      successfulEventId = event.eventId();
    }

    int attempts() {
      return attempts.get();
    }

    UUID successfulEventId() {
      return successfulEventId;
    }
  }

  @Namespace("permanently-failing-projection")
  static class PermanentlyFailingProjection {

    private final AtomicInteger attempts = new AtomicInteger();
    private volatile UUID successfulEventId;

    @EventHandler
    public void on(PermanentFailureTestEvent event) {
      attempts.incrementAndGet();
      throw new IllegalStateException("Permanent projection failure for " + event.eventId());
    }

    @EventHandler
    public void on(EventAfterPermanentFailure event) {
      successfulEventId = event.eventId();
    }

    int attempts() {
      return attempts.get();
    }

    UUID successfulEventId() {
      return successfulEventId;
    }
  }

  @TestConfiguration
  static class RecoveryConfig {

    /** Lets the test's own event types be appended alongside the application's events. */
    @Bean
    @Primary
    EventContentSeparator recoveryEventContentSeparator(EventJson json) {
      var eventTypes = new HashMap<String, Class<?>>(EventTypes.all());
      for (Class<?> type :
          List.of(
              RecoveryTestEvent.class,
              PermanentFailureTestEvent.class,
              EventAfterPermanentFailure.class)) {
        eventTypes.put(new MessageType(type).name(), type);
      }
      return new EventContentSeparator(json, eventTypes);
    }

    @Bean
    FailOnceProjection failOnceProjection() {
      return new FailOnceProjection();
    }

    @Bean
    PermanentlyFailingProjection permanentlyFailingProjection() {
      return new PermanentlyFailingProjection();
    }

    @Bean
    EventProcessorDefinition recoveringProjectionProcessor() {
      return EventProcessorDefinition.pooledStreamingMatching("recovering-projection")
          .customized(
              configuration -> configuration.errorHandler(PropagatingErrorHandler.instance()));
    }

    @Bean
    EventProcessorDefinition permanentlyFailingProjectionProcessor() {
      return EventProcessorDefinition.pooledStreamingMatching("permanently-failing-projection")
          .customized(
              configuration ->
                  configuration
                      .initialSegmentCount(1)
                      .maxClaimedSegments(1)
                      .batchSize(1)
                      .errorHandler(PropagatingErrorHandler.instance()));
    }
  }
}
