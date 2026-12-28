[![Build](https://github.com/dbohry/local-orquestrator/actions/workflows/build.yml/badge.svg)](https://github.com/dbohry/local-orquestrator/actions/workflows/build.yml)
[![Docker Pulls](https://img.shields.io/docker/pulls/dbohry/local-orquestrator)](https://hub.docker.com/r/dbohry/local-orquestrator)
[![Docker Image Size](https://img.shields.io/docker/image-size/dbohry/local-orquestrator/latest)](https://hub.docker.com/r/dbohry/local-orquestrator)
[![Java](https://img.shields.io/badge/Java-25-orange)](https://jdk.java.net/25/)

# Local Orchestrator

A lightweight auto-scaler for Docker Swarm services. Monitors CPU usage across cluster nodes and scales services up or down based on configurable thresholds.

## How It Works

The orchestrator periodically:

1. Lists all Swarm services with `autoscaling=true` label
2. Collects CPU stats from each running task via the Docker API on each node
3. Computes average CPU and applies the scaling policy (scale up/down by 1 replica)

A service outside `min-replicas`/`max-replicas` is moved back towards the limit first, without waiting for CPU stats.

## Architecture

```mermaid
flowchart TD
    A[Scheduled Poll] --> B[List Swarm Services]
    B --> C{autoscaling = true?}
    C -- No --> B
    C -- Yes --> D[Collect CPU stats from each task]
    D --> E[Compute average CPU %]
    E --> F{Above scale-up threshold?}
    F -- Yes --> G[Add 1 replica]
    E --> H{Below scale-down threshold?}
    H -- Yes --> I[Remove 1 replica]
    F -- No --> J[No action]
    H -- No --> J
    G --> K[Update Swarm service]
    I --> K
```

## Service Labels

Add these labels to any Swarm service to enable auto-scaling:

| Label | Default | Description |
|-------|---------|-------------|
| `autoscaling` | — | Set to `true` to enable |
| `min-replicas` | `1` | Minimum replica count |
| `max-replicas` | `5` | Maximum replica count |
| `scale-up-cpu` | `70` | CPU % threshold to add a replica |
| `scale-down-cpu` | `30` | CPU % threshold to remove a replica |

### Quiet hours (e.g. overnight)

Pin a service to a fixed replica count during a daily time window. While the window is active, CPU-based scaling is paused and the service is set straight to `quiet-replicas`; afterwards normal autoscaling scales it back up.

| Label | Default | Description |
|-------|---------|-------------|
| `quiet-hours` | — | Window as `HH:mm-HH:mm`, may cross midnight (e.g. `22:00-06:00`). Start inclusive, end exclusive |
| `quiet-replicas` | `1` | Replica count during the window |
| `quiet-timezone` | system zone | IANA zone id, e.g. `America/Sao_Paulo` (the container usually runs in UTC) |

`quiet-replicas` takes priority over `min-replicas` while the window is active, so a service can drop below its min overnight. When the window ends, normal autoscaling brings it back up to `min-replicas` (one replica per poll).

## Environment Variables

| Variable | Default | Description |
|----------|---------|-------------|
| `MANAGER_HOST` | `tcp://localhost:2375` | Docker Swarm manager endpoint |
| `DOCKER_API_PORT` | `2375` | Port used to reach the Docker API on worker nodes |
| `FREQUENCY` | `60000` | Polling interval in milliseconds |

## Stack Example

```yaml
services:
  orquestrator:
    image: dbohry/local-orquestrator:latest
    network_mode: "host"
    environment:
      - MANAGER_HOST=tcp://swarm-manager:2375
    deploy:
      update_config:
        order: start-first
      placement:
        constraints: [node.role == manager]
```

## Build & Run

```bash
# Build
./gradlew jar

# Run locally
./gradlew runOrch

# Docker
docker build -t local-orquestrator .
docker run -e MANAGER_HOST=tcp://swarm-manager:2375 local-orquestrator
```

## Requirements

- Java 25+
- Docker Swarm cluster with API exposed on worker nodes