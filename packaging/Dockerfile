# Local container image for the runtime services (built by `sbt dockerLocal`).
# The build context is the staging directory target/docker, which holds this file and app.jar.
# BASE_TAG and BASE_DIGEST are passed by the build from project/Versions.scala (temurinJreTag,
# temurinJreDigest); the defaults below only matter for a manual docker build and must match the
# ledger. The digest pins the image; the tag is kept for readability.
ARG BASE_TAG=17.0.21.1_2-jre-jammy
ARG BASE_DIGEST=sha256:0197d17ef5317724fda570ba2263b5e011fa32663339a880414fdb186884a611
FROM eclipse-temurin:${BASE_TAG}@${BASE_DIGEST}

RUN groupadd --system --gid 10001 scholarchain \
 && useradd --system --uid 10001 --gid 10001 --no-create-home --shell /usr/sbin/nologin scholarchain

WORKDIR /app
COPY --chown=10001:10001 app.jar /app/app.jar

USER 10001:10001

# Memory is sized as a percentage of the container limit, never an absolute heap size.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75.0 -XX:InitialRAMPercentage=25.0 -XX:+ExitOnOutOfMemoryError"

ENTRYPOINT ["java", "-jar", "/app/app.jar"]
