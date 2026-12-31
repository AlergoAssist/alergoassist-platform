FROM maven:3.9.15-eclipse-temurin-21@sha256:d6e32a254897415a445654a3c43c30fbc731a4d946cf5c66d1cb9184141c20c1 AS build
WORKDIR /build
COPY pom.xml ./
COPY services/identity-service/pom.xml services/identity-service/
COPY services/patient-service/pom.xml services/patient-service/
COPY services/appointment-service/pom.xml services/appointment-service/
COPY services/consultation-service/pom.xml services/consultation-service/
COPY services/notification-service/pom.xml services/notification-service/
COPY services/consultation-service/src/main/ services/consultation-service/src/main/
RUN --mount=type=cache,target=/root/.m2/repository,sharing=locked mvn -B -ntp -pl services/consultation-service -am -Dmaven.test.skip=true -Dproject.build.outputTimestamp=2000-01-01T00:00:00Z package

FROM eclipse-temurin:21-jre-jammy@sha256:48841ca9a17ccf207f8dcdb68fb35032e1994620c3a2458868ffbcd5afe9c3ba AS runtime
RUN apt-get update && apt-get upgrade -y && rm -rf /var/lib/apt/lists/* && groupadd --system --gid 10001 app && useradd --system --uid 10001 --gid app --home-dir /nonexistent --no-create-home app
WORKDIR /app
USER 10001:10001
EXPOSE 8084 9094
HEALTHCHECK --interval=10s --timeout=5s --start-period=45s --retries=5 CMD ["wget", "-q", "-T", "3", "-O", "/dev/null", "http://127.0.0.1:8084/actuator/health/readiness"]
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
FROM runtime AS ci
COPY ci-artifact/service.jar /app/service.jar
FROM runtime AS packaged
COPY --from=build /build/services/consultation-service/target/consultation-service-*.jar /app/service.jar
