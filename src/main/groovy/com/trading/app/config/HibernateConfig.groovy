package com.trading.app.config

import com.trading.app.repository.TenantAwareRepository
import com.trading.app.security.CurrentTenantResolver
import org.hibernate.cfg.AvailableSettings
import org.springframework.boot.autoconfigure.orm.jpa.HibernatePropertiesCustomizer
import org.springframework.data.jpa.repository.config.EnableJpaRepositories
import org.springframework.stereotype.Component

// Wires our CurrentTenantResolver into Hibernate so @TenantId filtering kicks in
// on every session. This is the canonical Hibernate 6 pattern — no aspects, no
// timing games, applies to lazy loads + JPQL. Load by id is NOT covered; see TenantAwareRepository.
@Component
@EnableJpaRepositories(basePackages = "com.trading.app", repositoryBaseClass = TenantAwareRepository)
class HibernateConfig implements HibernatePropertiesCustomizer {

    private final CurrentTenantResolver resolver

    HibernateConfig(CurrentTenantResolver resolver) {
        this.resolver = resolver
    }

    @Override
    void customize(Map<String, Object> hibernateProperties) {
        hibernateProperties.put(AvailableSettings.MULTI_TENANT_IDENTIFIER_RESOLVER, resolver)
    }
}
