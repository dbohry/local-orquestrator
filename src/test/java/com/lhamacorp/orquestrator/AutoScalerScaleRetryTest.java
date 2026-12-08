package com.lhamacorp.orquestrator;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.UpdateServiceCmd;
import com.github.dockerjava.api.exception.InternalServerErrorException;
import com.github.dockerjava.api.model.ResourceVersion;
import com.github.dockerjava.api.model.Service;
import com.github.dockerjava.api.model.ServiceModeConfig;
import com.github.dockerjava.api.model.ServiceReplicatedModeOptions;
import com.github.dockerjava.api.model.ServiceSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/** Scaling re-reads the service before updating and retries once on a Swarm version conflict. */
class AutoScalerScaleRetryTest {

    private static final Clock NIGHT = Clock.fixed(Instant.parse("2026-01-01T23:00:00Z"), ZoneOffset.UTC);
    private static final Map<String, String> PIN_TO_ONE =
            Map.of("autoscaling", "true", "quiet-hours", "22:00-06:00", "quiet-timezone", "UTC");

    private DockerClient client;
    private UpdateServiceCmd updateCmd;

    @BeforeEach
    void setUp() {
        client = mock(DockerClient.class, RETURNS_DEEP_STUBS);
        updateCmd = mock(UpdateServiceCmd.class);
        when(updateCmd.withVersion(anyLong())).thenReturn(updateCmd);
        when(client.updateServiceCmd(anyString(), any())).thenReturn(updateCmd);

        var listed = serviceWithVersion(4, 10L);   // stale copy from the list call
        var services = List.of(listed);
        when(client.listServicesCmd().exec()).thenReturn(services);
    }

    private Service serviceWithVersion(int replicas, long version) {
        var spec = new ServiceSpec()
                .withName("web")
                .withLabels(PIN_TO_ONE)
                .withMode(new ServiceModeConfig().withReplicated(new ServiceReplicatedModeOptions().withReplicas(replicas)));
        var service = mock(Service.class);
        when(service.getId()).thenReturn("svc-1");
        when(service.getSpec()).thenReturn(spec);
        var v = mock(ResourceVersion.class);
        when(v.getIndex()).thenReturn(version);
        when(service.getVersion()).thenReturn(v);
        return service;
    }

    private void run() {
        new AutoScaler(client, mock(ContainerStatsCollector.class), NIGHT).evaluate();
    }

    @Test
    void usesFreshVersionFromInspect_notTheStaleListedOne() {
        var fresh = serviceWithVersion(4, 42L);
        when(client.inspectServiceCmd("svc-1").exec()).thenReturn(fresh);

        run();

        verify(updateCmd).withVersion(42L);
        verify(updateCmd, never()).withVersion(10L);
    }

    @Test
    void retriesOnce_whenOutOfSequence() {
        var first = serviceWithVersion(4, 42L);
        var second = serviceWithVersion(4, 43L);
        when(client.inspectServiceCmd("svc-1").exec()).thenReturn(first).thenReturn(second);
        doThrow(new InternalServerErrorException("rpc error: code = Unknown desc = update out of sequence"))
                .doNothing()
                .when(updateCmd).exec();
        clearInvocations(client); // drop the calls made while stubbing

        run();

        var spec = ArgumentCaptor.forClass(ServiceSpec.class);
        verify(client, times(2)).updateServiceCmd(eq("svc-1"), spec.capture());
        assertEquals(1, spec.getValue().getMode().getReplicated().getReplicas());
        verify(updateCmd).withVersion(43L);
    }

    @Test
    void givesUpAfterSecondOutOfSequence() {
        var fresh = serviceWithVersion(4, 42L);
        when(client.inspectServiceCmd("svc-1").exec()).thenReturn(fresh);
        doThrow(new InternalServerErrorException("update out of sequence")).when(updateCmd).exec();
        clearInvocations(client);

        run(); // error is caught per service, not propagated

        verify(client, times(2)).updateServiceCmd(anyString(), any());
    }

    @Test
    void doesNotRetryOtherServerErrors() {
        var fresh = serviceWithVersion(4, 42L);
        when(client.inspectServiceCmd("svc-1").exec()).thenReturn(fresh);
        doThrow(new InternalServerErrorException("something else broke")).when(updateCmd).exec();
        clearInvocations(client);

        run();

        verify(client, times(1)).updateServiceCmd(anyString(), any());
    }
}
