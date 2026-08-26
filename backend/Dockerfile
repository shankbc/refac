# Multi-stage build: compile with Maven, run on a slim JRE.

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -q -DskipTests package

# Debian-based (not Alpine) runtime image so we can install Node.js + the GitHub Copilot CLI,
# which CopilotSdkPlannerClient shells out to at runtime when planner.provider=copilot.
# If you only ever run planner.provider=local, this CLI install is unused overhead — but
# keeping one image that supports both modes is simpler than maintaining two Dockerfiles.
FROM eclipse-temurin:21-jre-jammy

RUN apt-get update \
    && apt-get install -y --no-install-recommends curl gnupg ca-certificates \
    && curl -fsSL https://deb.nodesource.com/setup_20.x | bash - \
    && apt-get install -y --no-install-recommends nodejs \
    && npm install -g @github/copilot \
    && apt-get purge -y curl gnupg \
    && apt-get autoremove -y \
    && rm -rf /var/lib/apt/lists/*

WORKDIR /app
COPY --from=build /app/target/*.jar app.jar

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
