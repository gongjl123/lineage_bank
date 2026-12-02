# Supply approved internal Java 17 images, preferably pinned by digest.
ARG JAVA_BUILD_IMAGE
ARG JAVA_RUNTIME_IMAGE
FROM ${JAVA_BUILD_IMAGE} AS probe
WORKDIR /build
COPY deploy/HealthProbe.java .
RUN javac --release 17 HealthProbe.java

FROM ${JAVA_RUNTIME_IMAGE}
WORKDIR /app
COPY --from=probe /build/HealthProbe.class /opt/lineage-probe/HealthProbe.class
COPY val-start/target/val-start-1.0.0-SNAPSHOT.jar /app/lineage-bank.jar
USER 10001:10001
EXPOSE 8770
HEALTHCHECK --interval=30s --timeout=5s --start-period=120s --retries=3 CMD ["java", "-cp", "/opt/lineage-probe", "HealthProbe"]
ENTRYPOINT ["java", "-Dfile.encoding=UTF-8", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/lineage-bank.jar"]
