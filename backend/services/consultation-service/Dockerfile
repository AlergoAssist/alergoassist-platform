FROM maven:3.9.15-eclipse-temurin-21@sha256:d6e32a254897415a445654a3c43c30fbc731a4d946cf5c66d1cb9184141c20c1 AS build
WORKDIR /build
COPY pom.xml ./
COPY services/identity-service/pom.xml services/identity-service/
COPY services/patient-service/pom.xml services/patient-service/
COPY services/appointment-service/pom.xml services/appointment-service/
COPY services/consultation-service/pom.xml services/consultation-service/
COPY services/consultation-service/src/main/ services/consultation-service/src/main/
RUN --mount=type=cache,target=/root/.m2/repository,sharing=locked mvn -B -ntp -pl services/consultation-service -am -Dmaven.test.skip=true -Dproject.build.outputTimestamp=2000-01-01T00:00:00Z package

FROM eclipse-temurin:21.0.13.1_2-jre-alpine-3.24@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70 AS runtime
RUN apk add --no-cache busybox=1.37.0-r34 busybox-binsh=1.37.0-r34 ssl_client=1.37.0-r34 libcrypto3=3.5.10-r0 libssl3=3.5.10-r0 openssl=3.5.10-r0 libexpat=2.11.0-r0 zlib=1.4-r0 sqlite-libs=3.54.1-r1 && addgroup -S -g 10001 app && adduser -S -D -H -u 10001 -G app app
WORKDIR /app
USER 10001:10001
EXPOSE 8084 9094
HEALTHCHECK --interval=10s --timeout=5s --start-period=45s --retries=5 CMD ["wget", "-q", "-T", "3", "-O", "/dev/null", "http://127.0.0.1:8084/actuator/health/readiness"]
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
FROM runtime AS ci
COPY ci-artifact/service.jar /app/service.jar
FROM runtime AS packaged
COPY --from=build /build/services/consultation-service/target/consultation-service-*.jar /app/service.jar
