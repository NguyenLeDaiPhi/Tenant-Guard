package com.orderservice.tenancy.context;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TenantContextTest {

    @AfterEach
    void tearDown() {
        TenantContext.clear();
    }

    @Test
    void setAndGetTenantContext() {
        UUID tenantId = UUID.randomUUID();
        TenantContext.set(tenantId);

        assertThat(TenantContext.hasContext()).isTrue();
        assertThat(TenantContext.get()).isEqualTo(tenantId);
    }

    @Test
    void getWithoutSet_failsClosedWithIllegalStateException() {
        assertThat(TenantContext.hasContext()).isFalse();
        assertThatThrownBy(TenantContext::get)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No tenant context established");
    }

    @Test
    void clearRemovesContext() {
        UUID tenantId = UUID.randomUUID();
        TenantContext.set(tenantId);
        TenantContext.clear();

        assertThat(TenantContext.hasContext()).isFalse();
        assertThatThrownBy(TenantContext::get)
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void setNullThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> TenantContext.set(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tenantId must not be null");
    }
}
