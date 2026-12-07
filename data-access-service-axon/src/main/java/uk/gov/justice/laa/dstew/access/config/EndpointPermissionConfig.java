package uk.gov.justice.laa.dstew.access.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;
import uk.gov.justice.laa.dstew.access.config.interceptor.EndpointPermissionInterceptor;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionPolicy;
import uk.gov.justice.laa.dstew.access.security.EndpointPermissionProperties;

/** Wires the endpoint permission check. It is off unless {@code endpoint-permissions.enabled}. */
@Configuration
@EnableConfigurationProperties(EndpointPermissionProperties.class)
@ConditionalOnProperty(prefix = "endpoint-permissions", name = "enabled", havingValue = "true")
@ExcludeFromGeneratedCodeCoverage
public class EndpointPermissionConfig {

  @Bean
  EndpointPermissionPolicy endpointPermissionPolicy(EndpointPermissionProperties properties) {
    return new EndpointPermissionPolicy(properties);
  }

  @Bean
  EndpointPermissionInterceptor endpointPermissionInterceptor(
      EndpointPermissionPolicy policy, ServiceNameContext serviceNameContext) {
    return new EndpointPermissionInterceptor(policy, serviceNameContext);
  }
}
