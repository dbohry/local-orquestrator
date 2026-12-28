package com.lhamacorp.orquestrator;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.model.Service;
import com.github.dockerjava.api.model.ServiceModeConfig;
import com.github.dockerjava.api.model.ServiceReplicatedModeOptions;
import com.github.dockerjava.api.model.ServiceSpec;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.*;

class AutoScalerReplicaLimitsTest {

    private DockerClient client;
    private ContainerStatsCollector stats;

    @BeforeEach
    void setUp() {
        client = mock(DockerClient.class, RETURNS_DEEP_STUBS);
        stats = mock(ContainerStatsCollector.class);
    }

    private void service(int replicas) {
        var spec = new ServiceSpec()
                .withName("web")
                .withLabels(Map.of("autoscaling", "true", "min-replicas", "2", "max-replicas", "3"))
                .withMode(new ServiceModeConfig().withReplicated(new ServiceReplicatedModeOptions().withReplicas(replicas)));
        var service = mock(Service.class, RETURNS_DEEP_STUBS);
        when(service.getId()).thenReturn("svc-1");
        when(service.getSpec()).thenReturn(spec);
        when(client.listServicesCmd().exec()).thenReturn(List.of(service));
        when(client.inspectServiceCmd("svc-1").exec()).thenReturn(service);
        clearInvocations(client);
    }

    private long updatedReplicas() {
        var spec = ArgumentCaptor.forClass(ServiceSpec.class);
        verify(client).updateServiceCmd(eq("svc-1"), spec.capture());
        return spec.getValue().getMode().getReplicated().getReplicas();
    }

    @Test
    void scalesUpToMin_withoutNeedingCpuStats() {
        service(1);

        new AutoScaler(client, stats).evaluate();

        assertEquals(2, updatedReplicas());
        verify(client, never()).listTasksCmd();
        verifyNoInteractions(stats);
    }

    @Test
    void recoversFromZeroReplicas() {
        service(0);

        new AutoScaler(client, stats).evaluate();

        assertEquals(1, updatedReplicas());
    }

    @Test
    void scalesDownToMax_withoutNeedingCpuStats() {
        service(5);

        new AutoScaler(client, stats).evaluate();

        assertEquals(4, updatedReplicas());
        verifyNoInteractions(stats);
    }
}
