package com.orderservice.tenancy.context;

import java.util.UUID;
import java.util.regex.Pattern;

/**
 * Derives a deterministic, SQL-safe schema name from a tenant UUID.
 *
 * <h2>Derivation rule (ADR-003)</h2>
 * <pre>
 *   schema = "tenant_" + uuid.toString().replace("-", "").toLowerCase()
 * </pre>
 * Example: UUID {@code 7f8a1b2c-3d4e-5f60-8192-a3b4c5d6e7f8}
 * → {@code tenant_7f8a1b2c3d4e5f608192a3b4c5d6e7f8}
 *
 * <h2>Security contract</h2>
 * <ul>
 *   <li>This class accepts only {@link UUID} objects, never raw strings from
 *       external callers. The UUID type enforces structural validity upstream.</li>
 *   <li>The derived name is validated against
 *       {@code ^tenant_[a-f0-9]{32}$} before it is returned. Any schema name
 *       that does not match is rejected with an {@link IllegalStateException}.</li>
 *   <li>Because the hex output of a valid UUID only contains {@code [a-f0-9]},
 *       the validation guard is defence-in-depth rather than the primary protection;
 *       the primary protection is accepting only {@link UUID} inputs.</li>
 * </ul>
 *
 * <p>This is a static utility class and cannot be instantiated.
 */
public final class SchemaNameDeriver {

    /** Prefix prepended to the 32-character hex UUID. */
    static final String SCHEMA_PREFIX = "tenant_";

    /**
     * Validation pattern for the derived schema name.
     * Must match the {@code tenant_schema_registry_schema_name_check} DB constraint.
     */
    private static final Pattern SCHEMA_PATTERN =
            Pattern.compile("^tenant_[a-f0-9]{32}$");

    // Static utility class — not instantiable.
    private SchemaNameDeriver() {
        throw new UnsupportedOperationException("SchemaNameDeriver is a static utility class");
    }

    /**
     * Derives the Order-Service schema name for the given tenant.
     *
     * @param tenantId the immutable tenant UUID from Tenant Service
     * @return a validated schema name matching {@code ^tenant_[a-f0-9]{32}$}
     * @throws IllegalArgumentException if {@code tenantId} is {@code null}
     * @throws IllegalStateException    if the derived name fails the pattern check
     *                                  (should never happen with a valid UUID)
     */
    public static String derive(UUID tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId must not be null");
        }

        // Strip hyphens from the canonical UUID string and prepend the prefix.
        String hex = tenantId.toString().replace("-", "").toLowerCase();
        String schemaName = SCHEMA_PREFIX + hex;

        // Defence-in-depth: validate before returning.
        if (!SCHEMA_PATTERN.matcher(schemaName).matches()) {
            // This path is unreachable for a structurally valid UUID; it guards
            // against hypothetical future JDK changes in UUID.toString() output.
            throw new IllegalStateException(
                    "Derived schema name '" + schemaName +
                    "' does not match required pattern ^tenant_[a-f0-9]{32}$. " +
                    "This is an internal consistency error.");
        }

        return schemaName;
    }

    /**
     * Returns {@code true} if the supplied name matches the expected schema format.
     *
     * <p>Use this for pre-flight checks before issuing any SQL using the name.
     *
     * @param schemaName the name to validate
     * @return {@code true} iff the name matches {@code ^tenant_[a-f0-9]{32}$}
     */
    public static boolean isValid(String schemaName) {
        if (schemaName == null) {
            return false;
        }
        return SCHEMA_PATTERN.matcher(schemaName).matches();
    }
}
