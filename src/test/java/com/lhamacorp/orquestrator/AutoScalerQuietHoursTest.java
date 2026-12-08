package com.lhamacorp.orquestrator;

import com.github.dockerjava.api.DockerClient;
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
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

class AutoScalerQuietHoursTest {

    private static final Clock NIGHT = Clock.fixed(Instant.parse("2026-01-01T23:00:00Z"), ZoneOffset.UTC);
    private static final Clock DAY = Clock.fixed(Instant.parse("2026-01-01T12:00:00Z"), ZoneOffset.UTC);

    private DockerClient client;

    @BeforeEach
    void setUp() {
        client = mock(DockerClient.class, RETURNS_DEEP_STUBS);
    }

    private Service service(int replicas, Map<String, String> labels) {
        var spec = new ServiceSpec()
                .withName("web")
                .withLabels(labels)
                .withMode(new ServiceModeConfig().withReplicated(new ServiceReplicatedModeOptions().withReplicas(replicas)));
        var service = mock(Service.class, RETURNS_DEEP_STUBS);
        when(service.getId()).thenReturn("svc-1");
        when(service.getSpec()).thenReturn(spec);
        when(client.listServicesCmd().exec()).thenReturn(List.of(service));
        when(client.inspectServiceCmd("svc-1").exec()).thenReturn(service);
        return service;
    }

    private AutoScaler scaler(Clock clock) {
        return new AutoScaler(client, mock(ContainerStatsCollector.class), clock);
    }

    @Test
    void pinsToQuietReplicas_whenAutoscalingEnabledAndWindowActive() {
        service(4, Map.of("autoscaling", "true", "quiet-hours", "22:00-06:00", "quiet-timezone", "UTC"));

        scaler(NIGHT).evaluate();

        var spec = ArgumentCaptor.forClass(ServiceSpec.class);
        verify(client).updateServiceCmd(eq("svc-1"), spec.capture());
        assertEquals(1, spec.getValue().getMode().getReplicated().getReplicas());
    }

    @Test
    void ignoresQuietHours_whenAutoscalingLabelMissing() {
        service(4, Map.of("quiet-hours", "22:00-06:00", "quiet-timezone", "UTC"));

        scaler(NIGHT).evaluate();

        verify(client, never()).updateServiceCmd(anyString(), any());
        verify(client, never()).listTasksCmd();
    }

    @Test
    void ignoresQuietHours_whenAutoscalingNotTrue() {
        service(4, Map.of("autoscaling", "false", "quiet-hours", "22:00-06:00", "quiet-timezone", "UTC"));

        scaler(NIGHT).evaluate();

        verify(client, never()).updateServiceCmd(anyString(), any());
    }

    @Test
    void doesNothing_whenAlreadyAtQuietReplicas() {
        service(1, Map.of("autoscaling", "true", "quiet-hours", "22:00-06:00", "quiet-timezone", "UTC"));

        scaler(NIGHT).evaluate();

        verify(client, never()).updateServiceCmd(anyString(), any());
    }

    @Test
    void usesNormalScaling_outsideWindow() {
        service(4, Map.of("autoscaling", "true", "quiet-hours", "22:00-06:00", "quiet-timezone", "UTC"));
        when(client.listTasksCmd().withServiceFilter(anyString()).withStateFilter(any()).exec()).thenReturn(List.of());
        clearInvocations(client); // drop the calls made while stubbing

        scaler(DAY).evaluate();

        verify(client).listTasksCmd();                          // CPU path taken
        verify(client, never()).updateServiceCmd(anyString(), any()); // no tasks -> no decision
    }
}
