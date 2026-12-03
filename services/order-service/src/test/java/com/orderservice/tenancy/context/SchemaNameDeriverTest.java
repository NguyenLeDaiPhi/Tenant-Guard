package com.orderservice.tenancy.context;

import org.junit.jupiter.api.Test;

import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class SchemaNameDeriverTest {

    @Test
    void derivesCorrectSchemaNameFromUuid() {
        UUID tenantId = UUID.fromString("7f8a1b2c-3d4e-5f60-8192-a3b4c5d6e7f8");
        String schemaName = SchemaNameDeriver.derive(tenantId);

        assertThat(schemaName).isEqualTo("tenant_7f8a1b2c3d4e5f608192a3b4c5d6e7f8");
    }

    @Test
    void schemaNameMatchesExpectedPattern() {
        UUID tenantId = UUID.randomUUID();
        String schemaName = SchemaNameDeriver.derive(tenantId);

        assertThat(SchemaNameDeriver.isValid(schemaName)).isTrue();
        assertThat(schemaName).matches("^tenant_[a-f0-9]{32}$");
    }

    @Test
    void differentUuidsProduceDifferentSchemaNames() {
        UUID tenantA = UUID.randomUUID();
        UUID tenantB = UUID.randomUUID();

        assertThat(SchemaNameDeriver.derive(tenantA))
                .isNotEqualTo(SchemaNameDeriver.derive(tenantB));
    }

    @Test
    void sameUuidAlwaysProducesSameSchemaName() {
        UUID tenant = UUID.randomUUID();

        assertThat(SchemaNameDeriver.derive(tenant))
                .isEqualTo(SchemaNameDeriver.derive(tenant));
    }

    @Test
    void nullUuidThrowsIllegalArgumentException() {
        assertThatThrownBy(() -> SchemaNameDeriver.derive(null))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("tenantId must not be null");
    }

    @Test
    void isValidHandlesInvalidInputs() {
        assertThat(SchemaNameDeriver.isValid(null)).isFalse();
        assertThat(SchemaNameDeriver.isValid("")).isFalse();
        assertThat(SchemaNameDeriver.isValid("tenant_invalid_characters!")).isFalse();
        assertThat(SchemaNameDeriver.isValid("public")).isFalse();
        assertThat(SchemaNameDeriver.isValid("tenant_7f8a1b2c-3d4e-5f60-8192-a3b4c5d6e7f8")).isFalse(); // with hyphens
    }
}
