# syntax=docker/dockerfile:1@sha256:572cebbc2b15e6f84c077742952674889cb63cd5e9b80abdffcbe587b6f19183
#
# Multi-stage build, run by CI as `docker buildx build -f Containerfile .` for linux/amd64 and
# linux/arm64, each on its own kind of machine. Both base images are pinned by digest; Renovate moves tag
# and digest together. The major version of the JDK must equal the one of mise.toml (`mise run lint` checks
# it).

FROM eclipse-temurin:25.0.5.1_2-jdk-noble@sha256:4b8048a40721206a8880e8cd3a6a699fb3d94be4afb5c8ff587bbd8b303149a1 AS build
# Only what the JVM can load is linked: all of Java SE and what libraries commonly use, but no compiler and no
# other tool. A library that needs another module fails with NoClassDefFoundError: add the module here.
RUN jlink --output /runtime --no-header-files --no-man-pages --strip-java-debug-attributes \
      --add-modules java.se,jdk.charsets,jdk.crypto.cryptoki,jdk.jfr,jdk.management,jdk.naming.dns,jdk.net,jdk.unsupported,jdk.zipfs && \
    rm /runtime/bin/keytool /runtime/bin/rmiregistry /runtime/bin/jrunscript
WORKDIR /src
# A layer of its own, kept until the dependencies change. Gradle compares each with gradle/verification-metadata.xml.
COPY gradlew *.gradle.kts gradle.properties *.lockfile ./
COPY gradle ./gradle
RUN ./gradlew --no-daemon downloadDependencies
# Only what the build needs; add a COPY here (and to .dockerignore) for files the app reads.
COPY src/main ./src/main
RUN --network=none ./gradlew --no-daemon --offline bootJar
WORKDIR /app
RUN --network=none java -Djarmode=tools -jar /src/build/libs/app.jar extract --destination .
# Starts the app until its beans exist, before it listens or needs another system, and keeps the classes it loaded
# and linked: the start then takes two thirds of the time. The cache fits this JVM, collector and these jars only.
RUN --network=none PORT=8080 METRICS_PORT=9090 LOG_LEVEL=error SHUTDOWN_DELAY_SECS=0 REQUEST_TIMEOUT_SECS=20 \
    OTEL_EXPORTER_OTLP_ENDPOINT=http://localhost OTEL_METRICS_EXPORTER=none OTEL_LOGS_EXPORTER=none \
    /runtime/bin/java -XX:AOTCacheOutput=app.aot -Xlog:aot=error -XX:+UseSerialGC -Dspring.context.exit=onRefresh -jar app.jar

# distroless with the C library: no shell, no package manager; CA certificates and time zones; user 65532.
FROM gcr.io/distroless/base-debian13:nonroot@sha256:90ec1ffea069bc956aefca8e868eaf22db7126950e25fc63913c07a5c518ec75
WORKDIR /app
COPY --from=build /runtime /runtime
COPY --from=build /app/lib ./lib
COPY --from=build /app/app.aot /app/app.jar ./
USER 65532:65532
# By itself the JVM takes a quarter of the memory limit for the heap, and goes on after it ran out of it, in an
# unknown state. The other half is for classes, compiled code, stacks and buffers. The serial collector needs the
# least memory; with more than about 2 GiB and two CPUs take -XX:+UseG1GC, here and for the cache above.
ENTRYPOINT ["/runtime/bin/java", "-XX:AOTCache=/app/app.aot", "-XX:+UseSerialGC", "-XX:MaxRAMPercentage=50", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
