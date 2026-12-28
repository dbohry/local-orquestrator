package com.lhamacorp.orquestrator;

import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.InternalServerErrorException;
import com.github.dockerjava.api.model.Service;
import com.github.dockerjava.api.model.Task;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Clock;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Future;

import static com.github.dockerjava.api.model.TaskState.RUNNING;
import static java.util.Arrays.stream;
import static java.util.Optional.ofNullable;
import static java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor;

public class AutoScaler {

    private static final Logger log = LoggerFactory.getLogger(AutoScaler.class);

    private static final int MAX_SCALE_ATTEMPTS = 2;

    private final DockerClient managerClient;
    private final ContainerStatsCollector statsCollector;

    private final Clock clock;

    public AutoScaler(DockerClient managerClient, ContainerStatsCollector statsCollector) {
        this(managerClient, statsCollector, Clock.systemDefaultZone());
    }

    AutoScaler(DockerClient managerClient, ContainerStatsCollector statsCollector, Clock clock) {
        this.managerClient = managerClient;
        this.statsCollector = statsCollector;
        this.clock = clock;
    }

    public void evaluate() {
        try {
            List<Service> services = managerClient.listServicesCmd().exec();
            services.forEach(this::safeEvaluateService);
        } catch (Exception e) {
            log.error("Failed to evaluate services", e);
        }
    }

    private void safeEvaluateService(Service service) {
        try {
            evaluateService(service);
        } catch (Exception e) {
            String name = service.getSpec() != null ? service.getSpec().getName() : service.getId();
            log.error("Failed to evaluate service {}: {}", name, e.getMessage(), e);
        }
    }

    private void evaluateService(Service service) {
        ofNullable(service.getSpec()).ifPresent(spec -> {
            Map<String, String> labels = new HashMap<>(ofNullable(spec.getLabels()).orElseGet(HashMap::new));

            if (!"true".equals(labels.get("autoscaling"))) return;

            ScalingPolicy policy = ScalingPolicy.fromLabels(labels);
            long current = spec.getMode().getReplicated().getReplicas();

            var quiet = QuietHours.fromLabels(labels).filter(q -> q.isActive(clock));
            if (quiet.isPresent()) {
                long pinned = quiet.get().replicas();
                if (pinned != current) {
                    log.info("Service: {} | Quiet hours active | Replicas: {}/{} | Action: PIN", spec.getName(), current, pinned);
                    scale(service, pinned);
                }
                return;
            }

            // Replica limits don't depend on load, so enforce them even when stats are unavailable.
            if (current < policy.min() || current > policy.max()) {
                long target = policy.decide(current, Double.NaN);
                log.info("Service: {} | Outside replica limits | Replicas: {}/{} (Limits: {}-{}) | Action: {}",
                        spec.getName(), current, target, policy.min(), policy.max(), action(current, target));
                scale(service, target);
                return;
            }

            double avgCpu = collectServiceCpu(service);
            if (Double.isNaN(avgCpu)) {
                if (current > 0) log.warn("Service: {} | No CPU stats, skipping", spec.getName());
                return;
            }

            long target = policy.decide(current, avgCpu);

            if (target != current) {
                log.info("Service: {} | Load: {}% | Replicas: {}/{} (Limits: {}-{}) | Action: {}",
                        spec.getName(),
                        String.format("%.2f", avgCpu),
                        current,
                        target,
                        policy.min(),
                        policy.max(),
                        action(current, target)
                );
                scale(service, target);
            }
        });
    }

    private static String action(long current, long target) {
        return "SCALE " + (target > current ? "UP" : "DOWN");
    }

    private double collectServiceCpu(Service service) {
        List<Task> tasks = managerClient.listTasksCmd()
                .withServiceFilter(service.getId())
                .withStateFilter(RUNNING)
                .exec();

        try (ExecutorService executor = newVirtualThreadPerTaskExecutor()) {
            List<Future<Double>> futures = tasks.stream()
                    .filter(task -> {
                        var cs = task.getStatus().getContainerStatus();
                        return cs != null && cs.getContainerID() != null && !cs.getContainerID().isEmpty() && task.getNodeId() != null;
                    })
                    .map(task -> executor.submit(() -> statsCollector.getCpuPercent(
                            task.getStatus().getContainerStatus().getContainerID(),
                            task.getNodeId()
                    )))
                    .toList();

            double[] cpuValues = futures.stream()
                    .map(f -> {
                        try {
                            return f.get();
                        } catch (Exception e) {
                            return null;
                        }
                    })
                    .filter(Objects::nonNull)
                    .mapToDouble(Double::doubleValue)
                    .toArray();

            if (cpuValues.length == 0) return Double.NaN;
            return stream(cpuValues).average().orElse(Double.NaN);
        }
    }

    private void scale(Service service, long target) {
        for (int attempt = 1; ; attempt++) {
            // Re-read right before updating: the service list was fetched earlier in the poll
            // (stats collection is slow), so its version may be stale by now.
            Service fresh = managerClient.inspectServiceCmd(service.getId()).exec();
            var updatedSpec = fresh.getSpec();
            updatedSpec.getMode().getReplicated().withReplicas((int) target);
            try {
                managerClient.updateServiceCmd(fresh.getId(), updatedSpec)
                        .withVersion(fresh.getVersion().getIndex())
                        .exec();
                return;
            } catch (InternalServerErrorException e) {
                if (attempt >= MAX_SCALE_ATTEMPTS || !isOutOfSequence(e)) throw e;
                log.warn("Service {} changed during update (out of sequence), retrying", updatedSpec.getName());
            }
        }
    }

    private static boolean isOutOfSequence(InternalServerErrorException e) {
        return e.getMessage() != null && e.getMessage().contains("out of sequence");
    }
}
