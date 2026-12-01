FROM maven:3.9.15-eclipse-temurin-21-alpine@sha256:856fe78872c59d3b584a64d07693d5433cbf44e35b5ba1f2c911147f39f54266 AS build

WORKDIR /build
COPY pom.xml ./
COPY services/identity-service/pom.xml services/identity-service/
COPY services/patient-service/pom.xml services/patient-service/
COPY services/patient-service/src/main/ services/patient-service/src/main/
RUN --mount=type=cache,target=/root/.m2/repository,sharing=locked \
    mvn -B -ntp -pl services/patient-service -am -Dmaven.test.skip=true \
      -Dproject.build.outputTimestamp=2000-01-01T00:00:00Z package

FROM eclipse-temurin:21.0.13.1_2-jre-alpine-3.24@sha256:5d7689f47d670aca766b9503a70bccc2d73b4eb9221ae8f714ae958313c4ce70

# Apply Alpine security fixes pending a refreshed Temurin base.
RUN apk add --no-cache libexpat=2.11.0-r0 zlib=1.4-r0 \
    && addgroup -S -g 10001 app \
    && adduser -S -D -H -u 10001 -G app app
WORKDIR /app
COPY --from=build /build/services/patient-service/target/patient-service-*.jar /app/service.jar
USER 10001:10001
EXPOSE 8082
HEALTHCHECK --interval=10s --timeout=5s --start-period=45s --retries=5 \
    CMD ["wget", "-q", "-T", "3", "-O", "/dev/null", "http://127.0.0.1:8082/actuator/health/readiness"]
ENTRYPOINT ["java", "-jar", "/app/service.jar"]
