FROM eclipse-temurin:21-jdk AS build
WORKDIR /app
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN for attempt in 1 2 3; do \
      ./gradlew --no-daemon dependencies && break; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      sleep "$((attempt * 10))"; \
    done
COPY src src
RUN for attempt in 1 2 3; do \
      ./gradlew --no-daemon bootJar && break; \
      if [ "$attempt" -eq 3 ]; then exit 1; fi; \
      sleep "$((attempt * 10))"; \
    done

FROM eclipse-temurin:21-jre-alpine AS java
FROM axllent/mailpit:v1.27 AS mailpit
FROM postgres:18-alpine AS services
RUN addgroup -S almach && adduser -S -D -H -G almach almach
COPY docker/init-runtime.sh /docker-entrypoint-initdb.d/20-runtime.sh
COPY --chmod=755 docker/start.sh /usr/local/bin/almach-start
STOPSIGNAL SIGTERM
ENTRYPOINT ["/usr/local/bin/almach-start"]

FROM services AS debug
COPY --from=mailpit /mailpit /usr/local/bin/mailpit
EXPOSE 1025 8025

FROM services AS production
RUN apk add --no-cache libstdc++ zlib
ENV JAVA_HOME=/opt/java/openjdk
ENV PATH="/opt/java/openjdk/bin:${PATH}"
WORKDIR /app
COPY --from=java /opt/java/openjdk /opt/java/openjdk
COPY --from=build /app/build/libs/almach-0.1.0.jar /app/app.jar
EXPOSE 8080
