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

FROM eclipse-temurin:21-jre-alpine AS production
RUN apk add --no-cache su-exec && addgroup -S almach && adduser -S -D -H -G almach almach
WORKDIR /app
COPY --from=build /app/build/libs/almach-0.1.0.jar /app/app.jar
COPY --chmod=755 docker/start.sh /usr/local/bin/almach-start
EXPOSE 8080
STOPSIGNAL SIGTERM
ENTRYPOINT ["/usr/local/bin/almach-start"]
