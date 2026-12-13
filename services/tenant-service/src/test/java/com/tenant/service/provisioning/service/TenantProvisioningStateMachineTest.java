package com.tenant.service.provisioning.service;

import com.tenant.service.provisioning.entity.ProvisioningStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class TenantProvisioningStateMachineTest {

    @Test
    void enforcesCompletionAndStaleFailureGuards() {
        assertThat(TenantProvisioningStateMachine.applyCompletion(ProvisioningStatus.PENDING)).isTrue();
        assertThat(TenantProvisioningStateMachine.applyCompletion(ProvisioningStatus.IN_PROGRESS)).isTrue();
        assertThat(TenantProvisioningStateMachine.applyCompletion(ProvisioningStatus.FAILED)).isTrue();
        assertThat(TenantProvisioningStateMachine.applyCompletion(ProvisioningStatus.READY)).isFalse();

        assertThat(TenantProvisioningStateMachine.applyFailure(ProvisioningStatus.PENDING)).isTrue();
        assertThat(TenantProvisioningStateMachine.applyFailure(ProvisioningStatus.IN_PROGRESS)).isTrue();
        assertThat(TenantProvisioningStateMachine.applyFailure(ProvisioningStatus.READY)).isFalse();
    }
}
