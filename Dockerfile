# syntax=docker/dockerfile:1

# ============================================================
# Stage 1: build the application jar (needs the full JDK + Maven)
# ============================================================
FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

# Copy only the files needed to download dependencies first. Docker caches this layer,
# so changing source code does not re-download every dependency.
COPY mvnw pom.xml ./
COPY .mvn .mvn
COPY ledger-service ledger-service
COPY common-events common-events
RUN chmod +x mvnw

# Build only ledger-service (and anything it depends on). Tests run in CI, not here.
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl ledger-service -am package -DskipTests
# ============================================================
# Stage 2: small runtime image (only a JRE, no Maven, no source code)
# ============================================================
FROM eclipse-temurin:21-jre AS runtime
WORKDIR /app

# Run as a non-root user
RUN groupadd --system app && useradd --system --gid app --no-create-home app

COPY --from=build /workspace/ledger-service/target/*.jar app.jar

# Updates package lists, installs curl without optional dependencies, and removes cached package files to reduce image size.
RUN apt-get update && apt-get install -y --no-install-recommends curl \
    && rm -rf /var/lib/apt/lists/*

USER app
EXPOSE 8080

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
