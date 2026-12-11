package uk.gov.justice.laa.dstew.access.config;

import java.net.http.HttpClient;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;
import uk.gov.justice.laa.dstew.access.config.interceptor.OpaEndpointPermissionInterceptor;
import uk.gov.justice.laa.dstew.access.security.opa.OpaAuthorizationClient;
import uk.gov.justice.laa.dstew.access.security.opa.OpaPermissionProperties;

/**
 * Wires the OPA-backed endpoint permission check. It is off unless {@code
 * endpoint-permissions.enabled} is true.
 */
@Configuration
@EnableConfigurationProperties(OpaPermissionProperties.class)
@ConditionalOnProperty(prefix = "endpoint-permissions", name = "enabled", havingValue = "true")
@ExcludeFromGeneratedCodeCoverage
public class OpaEndpointPermissionConfig {

  @Bean
  OpaAuthorizationClient opaAuthorizationClient(
      RestClient.Builder builder, OpaPermissionProperties properties) {
    var httpClient = HttpClient.newBuilder().connectTimeout(properties.opa().timeout()).build();
    var requestFactory = new JdkClientHttpRequestFactory(httpClient);
    requestFactory.setReadTimeout(properties.opa().timeout());
    return new OpaAuthorizationClient(
        builder
            .baseUrl(properties.opa().baseUrl().toString())
            .requestFactory(requestFactory)
            .build());
  }

  @Bean
  OpaEndpointPermissionInterceptor opaEndpointPermissionInterceptor(
      OpaPermissionProperties properties,
      OpaAuthorizationClient opaClient,
      ServiceNameContext serviceNameContext) {
    return new OpaEndpointPermissionInterceptor(properties, opaClient, serviceNameContext);
  }
}
