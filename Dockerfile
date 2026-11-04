# Multi-stage build: compile with Maven and a full JDK, run on a JRE-only image.
#
# Base images are pinned to a patch release and its digest, so every build uses
# exactly the same images. To upgrade, update both the tag and the digest.

# ---- Build stage ----
FROM maven:3.9.16-eclipse-temurin-17@sha256:1a352420f7aba21f5ad08df31bab55f74c013fb491f1ae8ab1dd7ff9ed698584 AS build
WORKDIR /workspace

# Maven wrapper, its config and the pom first: dependencies are downloaded in
# their own layer, so code-only changes reuse the cached dependencies.
COPY mvnw pom.xml ./
COPY .mvn .mvn
RUN chmod +x mvnw && ./mvnw -B -q dependency:go-offline

# Build the executable Spring Boot jar. Tests need PostgreSQL, so they run
# outside the image build (./mvnw test). The jar name comes from the pom's
# artifactId and version; update it here if either changes.
COPY src src
RUN ./mvnw -B -q package -DskipTests \
    && cp target/booking-api-0.0.1-SNAPSHOT.jar app.jar

# ---- Runtime stage ----
FROM eclipse-temurin:17.0.21_9-jre@sha256:2a996a534890f1bee252fab23a0c01e773e9e1dc0e4700e8f0f6a2697c6cbf76
WORKDIR /app

# Dedicated non-root user to run the application.
RUN groupadd --system spring \
    && useradd --system --gid spring --no-create-home spring

# Only the executable jar is copied from the build stage.
COPY --from=build --chown=spring:spring /workspace/app.jar app.jar

USER spring

# No Spring profile is set, so the container uses the production configuration:
# DB_URL, DB_USERNAME and DB_PASSWORD must be supplied as environment variables.
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
