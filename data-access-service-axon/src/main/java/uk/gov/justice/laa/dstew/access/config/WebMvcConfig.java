package uk.gov.justice.laa.dstew.access.config;

import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;
import uk.gov.justice.laa.dstew.access.ExcludeFromGeneratedCodeCoverage;
import uk.gov.justice.laa.dstew.access.config.interceptor.OpaEndpointPermissionInterceptor;
import uk.gov.justice.laa.dstew.access.config.interceptor.ServiceNameInterceptor;

/** Registers HTTP interceptors for API requests. */
@Configuration
@ExcludeFromGeneratedCodeCoverage
public class WebMvcConfig implements WebMvcConfigurer {

  private final ServiceNameInterceptor serviceNameInterceptor;
  private final ObjectProvider<OpaEndpointPermissionInterceptor> opaEndpointPermissionInterceptor;

  public WebMvcConfig(
      ServiceNameInterceptor serviceNameInterceptor,
      ObjectProvider<OpaEndpointPermissionInterceptor> opaEndpointPermissionInterceptor) {
    this.serviceNameInterceptor = serviceNameInterceptor;
    this.opaEndpointPermissionInterceptor = opaEndpointPermissionInterceptor;
  }

  /** The permission check needs the service name, so it is registered after the service name. */
  @Override
  public void addInterceptors(InterceptorRegistry registry) {
    registry.addInterceptor(serviceNameInterceptor).addPathPatterns("/api/**");
    opaEndpointPermissionInterceptor.ifAvailable(
        interceptor -> registry.addInterceptor(interceptor).addPathPatterns("/api/**"));
  }
}
