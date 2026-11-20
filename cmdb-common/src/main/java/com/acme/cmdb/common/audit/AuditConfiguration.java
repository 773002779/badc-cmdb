package com.acme.cmdb.common.audit;

import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Registers a no-op {@link AuditSink} so the application can start before the
 * persisting implementation exists. A real sink bean takes precedence.
 */
@Configuration(proxyBeanMethods = false)
public class AuditConfiguration {

    @Bean
    @ConditionalOnMissingBean(AuditSink.class)
    public AuditSink noopAuditSink() {
        return entry -> {
        };
    }
}