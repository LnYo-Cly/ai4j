# syntax=docker/dockerfile:1.7
# Multi-stage production image for ai4j-harness-hub:
#   Stage 1: Build same-origin AI4J Studio Web GUI (ai4j-desktop/dist)
#   Stage 2: Build ai4j-harness-hub executable Fat JAR with JDK 21 + Spring Boot 3 (-Psb3)
#   Stage 3: Minimal non-root JRE 21 runtime with Virtual Threads enabled by default

FROM --platform=$BUILDPLATFORM oven/bun:1-alpine AS ui-builder
WORKDIR /workspace/ai4j-desktop
COPY ai4j-desktop/package.json ai4j-desktop/bun.lock ./
RUN bun install --frozen-lockfile
COPY ai4j-desktop/ ./
RUN bun run build

FROM --platform=$BUILDPLATFORM maven:3.9.9-eclipse-temurin-21 AS java-builder
WORKDIR /workspace
COPY pom.xml spotbugs-exclude.xml ./
COPY ai4j-extension-api/ ai4j-extension-api/
COPY ai4j-a2ui/ ai4j-a2ui/
COPY ai4j-plugin-ask-user/ ai4j-plugin-ask-user/
COPY ai4j/ ai4j/
COPY ai4j-mcp/ ai4j-mcp/
COPY ai4j-rag/ ai4j-rag/
COPY ai4j-document-tika/ ai4j-document-tika/
COPY ai4j-sandbox/ ai4j-sandbox/
COPY ai4j-agent/ ai4j-agent/
COPY ai4j-a2a/ ai4j-a2a/
COPY ai4j-plugin-colab/ ai4j-plugin-colab/
COPY ai4j-plugin-codeact/ ai4j-plugin-codeact/
COPY ai4j-plugin-sandbox-docker/ ai4j-plugin-sandbox-docker/
COPY ai4j-testing/ ai4j-testing/
COPY ai4j-harness/ ai4j-harness/
COPY ai4j-plugin-auth-local/ ai4j-plugin-auth-local/
COPY ai4j-plugin-auth-satoken/ ai4j-plugin-auth-satoken/
COPY ai4j-plugin-auth-oidc/ ai4j-plugin-auth-oidc/
COPY ai4j-plugin-auth-directory/ ai4j-plugin-auth-directory/
COPY ai4j-plugin-redis/ ai4j-plugin-redis/
COPY ai4j-plugin-easytier/ ai4j-plugin-easytier/
COPY ai4j-ambient/ ai4j-ambient/
COPY ai4j-plugin-channel/ ai4j-plugin-channel/
COPY ai4j-coding/ ai4j-coding/
COPY ai4j-cli/ ai4j-cli/
COPY ai4j-web/ ai4j-web/
COPY ai4j-spring-boot-starter/ ai4j-spring-boot-starter/
COPY ai4j-harness-hub/ ai4j-harness-hub/
COPY ai4j-flowgram-spring-boot-starter/ ai4j-flowgram-spring-boot-starter/
COPY ai4j-flowgram-demo/ ai4j-flowgram-demo/
COPY ai4j-bom/ ai4j-bom/

# Build upstream modules once and package ai4j-harness-hub with Spring Boot 3.4+ (-Psb3)
RUN mvn -B -ntp -T 1C -pl ai4j-harness-hub -am \
      -DskipTests -Droot.publish.skip=false \
      -Dspotbugs.skip=true -Danimal.sniffer.skip=true -Djacoco.skip=true -Djapicmp.skip=true \
      install && \
    mvn -B -ntp -pl ai4j-harness-hub -Psb3 \
      -DskipTests -Dspotbugs.skip=true -Djacoco.skip=true \
      package && \
    cp ai4j-harness-hub/target/ai4j-harness-hub-*-exec.jar /workspace/ai4j-harness-hub.jar

FROM eclipse-temurin:21-jre-alpine AS runtime
LABEL org.opencontainers.image.title="ai4j-harness-hub" \
      org.opencontainers.image.description="Standalone pure-center control plane for ai4j-harness (zero local execution)" \
      org.opencontainers.image.source="https://github.com/LnYo-Cly/ai4j"

RUN addgroup -g 10001 -S ai4j && \
    adduser -u 10001 -S -G ai4j -h /var/lib/ai4j ai4j && \
    mkdir -p /opt/ai4j/ui /opt/ai4j/plugins /var/lib/ai4j/harness-hub && \
    chown -R ai4j:ai4j /opt/ai4j /var/lib/ai4j

WORKDIR /opt/ai4j
COPY --from=java-builder --chown=ai4j:ai4j /workspace/ai4j-harness-hub.jar /opt/ai4j/ai4j-harness-hub.jar
COPY --from=ui-builder --chown=ai4j:ai4j /workspace/ai4j-desktop/dist/ /opt/ai4j/ui/

ENV SPRING_THREADS_VIRTUAL_ENABLED=true \
    AI4J_HARNESS_HUB_PORT=8080 \
    AI4J_HARNESS_HUB_DATA_DIR=/var/lib/ai4j/harness-hub \
    AI4J_HARNESS_HUB_PLUGINS_DIR=/opt/ai4j/plugins \
    AI4J_HARNESS_HUB_UI_DIR=/opt/ai4j/ui \
    AI4J_HARNESS_HUB_UI_ENABLED=true \
    AI4J_HARNESS_PUBLIC_BOARD_ENABLED=false \
    JAVA_OPTS="-XX:MaxRAMPercentage=75.0 -XX:+UseG1GC"

USER ai4j:ai4j
EXPOSE 8080

HEALTHCHECK --interval=15s --timeout=5s --start-period=25s --retries=4 \
  CMD wget -q -O - http://127.0.0.1:${AI4J_HARNESS_HUB_PORT:-8080}/actuator/health/readiness | grep -q '"UP"' || exit 1

ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /opt/ai4j/ai4j-harness-hub.jar \"$@\"", "--"]
