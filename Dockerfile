# syntax=docker/dockerfile:1

# One Dockerfile for every service in this repository.
# Choose the service with a build argument:
#   docker build --build-arg SERVICE=ledger-service .
#   docker build --build-arg SERVICE=notification-service .
# (docker compose passes it for you.)
ARG SERVICE=ledger-service

# ============================================================
# Stage 1: build the jar (needs the full JDK + Maven)
# ============================================================
FROM eclipse-temurin:21-jdk AS build
ARG SERVICE
WORKDIR /workspace

COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw

# All modules are copied because they are listed in the parent pom.
# "-pl <service> -am" builds only the chosen service plus the modules it depends on (common-events).
# Tests are skipped here on purpose: they need Docker (Testcontainers) and are run by the CI pipeline.
COPY common-events common-events
COPY ledger-service ledger-service
COPY notification-service notification-service
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl ${SERVICE} -am package -DskipTests

# ============================================================
# Stage 2: small runtime image (only a JRE, no Maven, no source code)
# ============================================================
FROM eclipse-temurin:21-jre AS runtime
ARG SERVICE
WORKDIR /app

# curl is used by the docker compose health checks
RUN apt-get update \
    && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

# Run as a non-root user
RUN groupadd --system app && useradd --system --gid app --no-create-home app

COPY --from=build /workspace/${SERVICE}/target/*.jar app.jar

USER app
# ledger-service listens on 8080, notification-service on 8081
EXPOSE 8080 8081

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
