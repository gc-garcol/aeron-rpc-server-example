# Runtime image only: build the jar first with ./mvnw package (scripts/k8s/up.sh does both).
FROM eclipse-temurin:25-jre

RUN groupadd --system --gid 10001 auction \
 && useradd --system --uid 10001 --gid auction --home-dir /app --no-create-home auction

WORKDIR /app
COPY target/auction-gateway.jar /app/auction-gateway.jar

# Flags Agrona/Aeron need on Java 25, plus a heap sized from the container memory limit.
ENV JDK_JAVA_OPTIONS="--add-opens java.base/jdk.internal.misc=ALL-UNNAMED --add-opens java.base/sun.nio.ch=ALL-UNNAMED --sun-misc-unsafe-memory-access=allow --enable-native-access=ALL-UNNAMED -XX:MaxRAMPercentage=60"

USER 10001
ENTRYPOINT ["java", "-jar", "/app/auction-gateway.jar"]
