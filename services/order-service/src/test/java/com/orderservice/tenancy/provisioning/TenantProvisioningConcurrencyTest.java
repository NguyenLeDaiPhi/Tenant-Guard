package com.orderservice.tenancy.provisioning;

import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import com.orderservice.platform.repository.TenantSchemaRegistryRepository;
import com.orderservice.test.OrderServiceTestContainerBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class TenantProvisioningConcurrencyTest extends OrderServiceTestContainerBase {

    @Autowired
    private TenantProvisioningService provisioningService;

    @Autowired
    private TenantSchemaRegistryRepository registryRepository;

    @Test
    void concurrentProvisioningForSameTenant_handledSafelyWithoutCorruption() throws Exception {
        UUID tenantId = UUID.randomUUID();
        int threads = 5;
        ExecutorService executor = Executors.newFixedThreadPool(threads);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(threads);

        List<ProvisioningResult> successes = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger conflicts = new AtomicInteger();
        AtomicInteger errors = new AtomicInteger();

        for (int i = 0; i < threads; i++) {
            final String reqId = "concurrent-req-" + i;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    ProvisioningResult res = provisioningService.provision(
                            new ProvisioningRequest(tenantId, reqId));
                    successes.add(res);
                } catch (TenantProvisioningException ex) {
                    if (ex.isConflict()) {
                        conflicts.incrementAndGet();
                    } else {
                        errors.incrementAndGet();
                    }
                } catch (Exception ex) {
                    errors.incrementAndGet();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean completed = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertThat(completed).isTrue();
        assertThat(errors.get()).isEqualTo(0);
        assertThat(successes.size() + conflicts.get()).isEqualTo(threads);
        assertThat(successes.size()).isGreaterThanOrEqualTo(1);

        // Exactly one registry row exists and it must be READY
        TenantSchemaRegistry reg = registryRepository.findByTenantId(tenantId).orElseThrow();
        assertThat(reg.getProvisioningStatus()).isEqualTo(ProvisioningStatus.READY);
    }

    @Test
    void concurrentProvisioningForDifferentTenants_allSucceedIndependently() throws Exception {
        int count = 3;
        ExecutorService executor = Executors.newFixedThreadPool(count);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(count);

        List<UUID> tenantIds = List.of(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        List<ProvisioningResult> results = Collections.synchronizedList(new ArrayList<>());

        for (UUID tId : tenantIds) {
            executor.submit(() -> {
                try {
                    startLatch.await();
                    results.add(provisioningService.provision(
                            new ProvisioningRequest(tId, "req-" + tId)));
                } catch (Exception ex) {
                    // unexpected
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        boolean completed = doneLatch.await(30, TimeUnit.SECONDS);
        executor.shutdown();

        assertThat(completed).isTrue();
        assertThat(results).hasSize(count);
        for (ProvisioningResult r : results) {
            assertThat(r.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        }
    }

    @Test
    void retryAfterFailure_succeeds() {
        UUID tenantId = UUID.randomUUID();

        // Simulate pre-existing FAILED state in registry
        TenantSchemaRegistry failedRecord = TenantSchemaRegistry.builder()
                .tenantId(tenantId)
                .schemaName("tenant_" + tenantId.toString().replace("-", "").toLowerCase())
                .provisioningStatus(ProvisioningStatus.FAILED)
                .errorCode("SIMULATED_FAILURE")
                .errorMessage("Simulated earlier migration failure")
                .createdAt(java.time.OffsetDateTime.now())
                .updatedAt(java.time.OffsetDateTime.now())
                .build();
        registryRepository.save(failedRecord);

        // Retry provisioning
        ProvisioningResult retryResult = provisioningService.provision(
                new ProvisioningRequest(tenantId, "retry-req"));

        assertThat(retryResult.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        TenantSchemaRegistry recovered = registryRepository.findByTenantId(tenantId).orElseThrow();
        assertThat(recovered.getProvisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        assertThat(recovered.getErrorCode()).isNull();
    }
}
