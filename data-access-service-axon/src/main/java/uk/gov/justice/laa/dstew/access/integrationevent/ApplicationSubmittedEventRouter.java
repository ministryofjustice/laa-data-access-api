package uk.gov.justice.laa.dstew.access.integrationevent;

import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.util.UUID;
import lombok.RequiredArgsConstructor;
import org.axonframework.messaging.core.annotation.Namespace;
import org.axonframework.messaging.core.unitofwork.ProcessingLifecycle;
import org.axonframework.messaging.eventhandling.EventMessage;
import org.axonframework.messaging.eventhandling.annotation.EventHandler;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnBean;
import org.springframework.stereotype.Component;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;
import uk.gov.justice.laa.dstew.access.command.application.ApplicationCreatedEvent;
import uk.gov.justice.laa.dstew.access.command.application.update.ApplicationUpdatedEvent;
import uk.gov.justice.laa.dstew.access.config.interceptor.RequestMetadataDispatchInterceptor;
import uk.gov.justice.laa.dstew.access.observability.ErrorReporter;
import uk.gov.justice.laa.dstew.access.query.ProjectionReadinessGateway;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationSubmissionProjectedQuery;
import uk.gov.justice.laa.dstew.access.query.application.ApplicationVersionProjectedQuery;

/**
 * Schedules non-replayable integration-event publication after the command commit.
 *
 * <p>Consumers read the Application back as soon as they receive the event, so publication waits
 * for the Application projection to reflect the submission. If the wait times out the event is
 * still published, and a consumer may briefly receive {@code 404} until the projection catches up.
 */
@Component
@ConditionalOnBean(ApplicationSubmittedPublisher.class)
@Namespace("application-submitted-publisher")
@ExcludeFromGeneratedCodeCoverage
@RequiredArgsConstructor
public class ApplicationSubmittedEventRouter {

  private static final Logger LOG = LoggerFactory.getLogger(ApplicationSubmittedEventRouter.class);
  private static final String SUBMITTED = "APPLICATION_SUBMITTED";

  private final ApplicationSubmittedPublisher publisher;
  private final ProjectionReadinessGateway projectionGateway;
  private final Clock clock;
  private final MeterRegistry meterRegistry;
  private final ErrorReporter errorReporter;

  /** Schedules publication only for Applications created directly in submitted state. */
  @EventHandler
  public void on(
      ApplicationCreatedEvent event, EventMessage message, ProcessingLifecycle lifecycle) {
    if (!SUBMITTED.equals(event.status())) {
      return;
    }
    String correlationId = correlationId(message);
    lifecycle.runOnAfterCommit(
        ignored ->
            publishWhenProjected(
                new ApplicationSubmissionProjectedQuery(event.applicationId()),
                applicationSubmittedEvent(event.applicationId(), 0L, correlationId)));
  }

  /** Schedules publication only for updates that cross into submitted state. */
  @EventHandler
  public void on(
      ApplicationUpdatedEvent event, EventMessage message, ProcessingLifecycle lifecycle) {
    if (!event.enteredSubmitted()) {
      return;
    }
    String correlationId = correlationId(message);
    lifecycle.runOnAfterCommit(
        ignored ->
            publishWhenProjected(
                new ApplicationVersionProjectedQuery(
                    event.applicationId(), event.applicationVersion()),
                applicationSubmittedEvent(
                    event.applicationId(), event.applicationVersion(), correlationId)));
  }

  private void publishWhenProjected(Object readinessQuery, ApplicationSubmittedEvent event) {
    try {
      if (!projectionGateway.awaitProjection(readinessQuery)) {
        LOG.warn(
            "Application projection not ready before publishing ApplicationSubmitted event:"
                + " applicationId={}, applicationVersion={}, correlationId={}",
            event.data().applicationId(),
            event.data().applicationVersion(),
            event.correlationId());
      }
    } catch (RuntimeException exception) {
      LOG.warn(
          "Projection wait failed before publishing ApplicationSubmitted event: applicationId={}",
          event.data().applicationId(),
          exception);
    }
    publishSafely(event);
  }

  private ApplicationSubmittedEvent applicationSubmittedEvent(
      UUID applicationId, long applicationVersion, String correlationId) {
    return new ApplicationSubmittedEvent(
        "ApplicationSubmitted",
        1,
        UUID.randomUUID(),
        clock.instant(),
        "laa-data-access-api",
        correlationId,
        new ApplicationSubmittedData(applicationId, null, applicationVersion));
  }

  private String correlationId(EventMessage message) {
    Object value =
        message.metadata().get(RequestMetadataDispatchInterceptor.CORRELATION_ID_METADATA_KEY);
    return value == null || value.toString().isBlank() ? message.identifier() : value.toString();
  }

  private void publishSafely(ApplicationSubmittedEvent event) {
    try {
      publisher.publish(event);
      recordPublication("success");
      LOG.info(
          "Published ApplicationSubmitted event: eventId={}, applicationId={},"
              + " applicationVersion={}, correlationId={}, eventAgeSeconds={}",
          event.eventId(),
          event.data().applicationId(),
          event.data().applicationVersion(),
          event.correlationId(),
          eventAgeSeconds(event));
    } catch (RuntimeException exception) {
      recordPublication("failure");
      errorReporter.report(
          "Failed to publish ApplicationSubmitted event after commit: eventId=%s, applicationId=%s,"
                  .formatted(event.eventId(), event.data().applicationId())
              + " applicationVersion=%s, correlationId=%s, eventAgeSeconds=%s"
                  .formatted(
                      event.data().applicationVersion(),
                      event.correlationId(),
                      eventAgeSeconds(event)),
          exception);
    }
  }

  private void recordPublication(String outcome) {
    meterRegistry.counter("application.submitted.publication", "outcome", outcome).increment();
  }

  private long eventAgeSeconds(ApplicationSubmittedEvent event) {
    return Math.max(0, java.time.Duration.between(event.occurredAt(), clock.instant()).toSeconds());
  }
}
