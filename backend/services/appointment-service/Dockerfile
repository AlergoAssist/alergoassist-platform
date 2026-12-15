FROM maven:3.9.15-eclipse-temurin-21-alpine@sha256:856fe78872c59d3b584a64d07693d5433cbf44e35b5ba1f2c911147f39f54266 AS build

WORKDIR /build
COPY pom.xml ./
COPY services/identity-service/pom.xml services/identity-service/
COPY services/patient-service/pom.xml services/patient-service/
COPY services/appointment-service/pom.xml services/appointment-service/
COPY services/consultation-service/pom.xml services/consultation-service/
COPY services/appointment-service/src/main/ services/appointment-service/src/main/
RUN --mount=type=cache,target=/root/.m2/repository,sharing=locked \
    mvn -B -ntp -pl services/appointment-service -am -Dmaven.test.skip=true \
      -Dproject.build.outputTimestamp=2000-01-01T00:00:00Z package

FROM eclipse-temurin:21.0.13.1_2-jre-alpine-3.24@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime

# Match the runtime security fixes applied by the existing services.
RUN apk add --no-cache \
      busybox=1.37.0-r32 busybox-binsh=1.37.0-r32 ssl_client=1.37.0-r32 \
      libcrypto3=3.5.10-r0 libssl3=3.5.10-r0 openssl=3.5.10-r0 \
      libexpat=2.11.0-r0 zlib=1.4-r0 sqlite-libs=3.54.1-r0 \
    && addgroup -S -g 10001 app \
    && adduser -S -D -H -u 10001 -G app app
WORKDIR /app
USER 10001:10001
EXPOSE 8083
HEALTHCHECK --interval=10s --timeout=5s --start-period=45s --retries=5 \
    CMD ["wget", "-q", "-T", "3", "-O", "/dev/null", "http://127.0.0.1:8083/actuator/health/readiness"]
ENTRYPOINT ["java", "-jar", "/app/service.jar"]

FROM runtime AS ci
COPY ci-artifact/service.jar /app/service.jar

FROM runtime AS packaged
COPY --from=build /build/services/appointment-service/target/appointment-service-*.jar /app/service.jar
