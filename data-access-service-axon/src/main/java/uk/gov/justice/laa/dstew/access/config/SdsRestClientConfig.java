package uk.gov.justice.laa.dstew.access.config;

import java.io.IOException;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.convert.DurationStyle;
import org.springframework.boot.http.client.ClientHttpRequestFactoryBuilder;
import org.springframework.boot.http.client.HttpClientSettings;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpRequest;
import org.springframework.http.client.ClientHttpRequestExecution;
import org.springframework.http.client.ClientHttpRequestInterceptor;
import org.springframework.http.client.ClientHttpResponse;
import org.springframework.http.client.HttpComponentsClientHttpRequestFactory;
import org.springframework.security.oauth2.client.OAuth2AuthorizedClientManager;
import org.springframework.security.oauth2.client.web.client.OAuth2ClientHttpRequestInterceptor;
import org.springframework.web.client.RestClient;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;

/** Configures the RestClient bean used for outbound SDS API calls. */
@Configuration
@ExcludeFromGeneratedCodeCoverage
public class SdsRestClientConfig {

  /**
   * Creates a RestClient for SDS API calls. Micrometer automatically propagates trace context and
   * baggage (including correlation ID).
   */
  @Bean("sdsRestClient")
  RestClient sdsRestClient(
      RestClient.Builder builder,
      @Value("${app.sds-api.url}") String sdsApiUrl,
      @Value("${app.sds-api.client-registration-id}") String clientRegistrationId,
      @Qualifier("sdsOauth2AuthorizedClientManager")
          OAuth2AuthorizedClientManager authorizedClientManager) {
    var oauth2Interceptor = new OAuth2ClientHttpRequestInterceptor(authorizedClientManager);
    oauth2Interceptor.setClientRegistrationIdResolver(request -> clientRegistrationId);
    return builder
        .baseUrl(sdsApiUrl)
        .requestInterceptor(new SdsLoggingInterceptor())
        .requestInterceptor(oauth2Interceptor)
        .build();
  }

  @Bean(defaultCandidate = false)
  HttpComponentsClientHttpRequestFactory draftCleanupRequestFactory(
      HttpClientSettings settings,
      @Value("${app.sds-api.draft-cleanup-timeout:2s}") String configuredTimeout) {
    var timeout = DurationStyle.detectAndParse(configuredTimeout);
    if (timeout.toMillis() < 1) {
      throw new IllegalArgumentException("SDS draft cleanup timeout must be at least 1 ms");
    }
    var factory =
        ClientHttpRequestFactoryBuilder.httpComponents()
            .withHttpClientCustomizer(
                builder -> builder.disableAutomaticRetries().disableRedirectHandling())
            .build(settings.withTimeouts(timeout, timeout));
    factory.setConnectionRequestTimeout(timeout);
    return factory;
  }

  @Bean(defaultCandidate = false)
  RestClient sdsDraftCleanupRestClient(
      @Qualifier("sdsRestClient") RestClient sdsRestClient,
      @Qualifier("draftCleanupRequestFactory")
          HttpComponentsClientHttpRequestFactory requestFactory) {
    return sdsRestClient
        .mutate()
        .requestFactory(requestFactory)
        // The use case reports failure without upstream exception messages or request keys.
        .requestInterceptors(
            interceptors -> interceptors.removeIf(SdsLoggingInterceptor.class::isInstance))
        .build();
  }

  @Slf4j
  @ExcludeFromGeneratedCodeCoverage
  static class SdsLoggingInterceptor implements ClientHttpRequestInterceptor {

    private static final Set<String> SENSITIVE_HEADERS =
        Set.of("authorization", "x-api-key", "cookie", "set-cookie", "x-auth-token");

    @Override
    public ClientHttpResponse intercept(
        HttpRequest request, byte[] body, ClientHttpRequestExecution execution) throws IOException {

      long startTime = System.currentTimeMillis();
      String method = request.getMethod().name();
      String sanitizedUri = stripQueryString(request.getURI().toString());

      if (log.isDebugEnabled()) {
        log.atDebug()
            .addKeyValue("http.request.method", method)
            .addKeyValue("url.full", sanitizedUri)
            .addKeyValue("http.request.headers", sanitizeHeaders(request))
            .log("Outbound SDS request");
      } else {
        log.atInfo()
            .addKeyValue("http.request.method", method)
            .addKeyValue("url.full", sanitizedUri)
            .log("Outbound SDS request");
      }

      try {
        ClientHttpResponse response = execution.execute(request, body);

        long duration = System.currentTimeMillis() - startTime;
        int statusCode = response.getStatusCode().value();

        if (statusCode >= 200 && statusCode < 300) {
          log.atInfo()
              .addKeyValue("http.request.method", method)
              .addKeyValue("url.full", sanitizedUri)
              .addKeyValue("http.response.status_code", statusCode)
              .addKeyValue("event.duration", duration)
              .log("Outbound SDS response");
        } else if (statusCode >= 400 && statusCode < 500) {
          log.atWarn()
              .addKeyValue("http.request.method", method)
              .addKeyValue("url.full", sanitizedUri)
              .addKeyValue("http.response.status_code", statusCode)
              .addKeyValue("event.duration", duration)
              .log("Outbound SDS client error");
        } else if (statusCode >= 500) {
          log.atError()
              .addKeyValue("http.request.method", method)
              .addKeyValue("url.full", sanitizedUri)
              .addKeyValue("http.response.status_code", statusCode)
              .addKeyValue("event.duration", duration)
              .log("Outbound SDS server error");
        }

        return response;

      } catch (IOException e) {
        long duration = System.currentTimeMillis() - startTime;
        log.atError()
            .addKeyValue("http.request.method", method)
            .addKeyValue("url.full", sanitizedUri)
            .addKeyValue("event.duration", duration)
            .addKeyValue("error.message", e.getMessage())
            .setCause(e)
            .log("Outbound SDS request failed");
        throw e;
      }
    }

    private String stripQueryString(String uri) {
      int queryIndex = uri.indexOf('?');
      return queryIndex >= 0 ? uri.substring(0, queryIndex) : uri;
    }

    private Map<String, String> sanitizeHeaders(HttpRequest request) {
      return request.getHeaders().toSingleValueMap().entrySet().stream()
          .collect(
              Collectors.toMap(
                  Map.Entry::getKey,
                  entry ->
                      SENSITIVE_HEADERS.contains(entry.getKey().toLowerCase())
                          ? "[REDACTED]"
                          : entry.getValue()));
    }
  }
}
