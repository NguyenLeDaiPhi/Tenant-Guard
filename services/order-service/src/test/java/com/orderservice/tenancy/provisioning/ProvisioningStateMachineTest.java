package com.orderservice.tenancy.provisioning;

import com.orderservice.platform.entity.ProvisioningStatus;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProvisioningStateMachineTest {

    @Test
    void allowsLegalTransitions() {
        assertThatCode(() -> ProvisioningStateMachine.requireCanStart(null, false)).doesNotThrowAnyException();
        assertThatCode(() -> ProvisioningStateMachine.requireCanStart(ProvisioningStatus.PENDING, false))
                .doesNotThrowAnyException();
        assertThatCode(() -> ProvisioningStateMachine.requireCanStart(ProvisioningStatus.FAILED, false))
                .doesNotThrowAnyException();
        assertThatCode(() -> ProvisioningStateMachine.requireCanStart(ProvisioningStatus.PROVISIONING, true))
                .doesNotThrowAnyException();
        assertThatCode(() -> ProvisioningStateMachine.requireCanComplete(ProvisioningStatus.PROVISIONING))
                .doesNotThrowAnyException();
    }

    @Test
    void rejectsActiveProvisioningAndReadyRegression() {
        assertThatThrownBy(() -> ProvisioningStateMachine.requireCanStart(ProvisioningStatus.PROVISIONING, false))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProvisioningStateMachine.requireCanStart(ProvisioningStatus.READY, false))
                .isInstanceOf(IllegalStateException.class);
        assertThatThrownBy(() -> ProvisioningStateMachine.requireCanComplete(ProvisioningStatus.FAILED))
                .isInstanceOf(IllegalStateException.class);

        assertThat(ProvisioningStateMachine.canFail(ProvisioningStatus.READY)).isFalse();
        assertThat(ProvisioningStateMachine.canFail(ProvisioningStatus.PROVISIONING)).isTrue();
    }
}
