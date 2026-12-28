# One image, two roles: WAKEEL_ROLE=services runs the gRPC services and jobs,
# WAKEEL_ROLE=agent runs the chat and dashboard API against them.

FROM node:26-alpine AS web
WORKDIR /src/web
COPY web/package.json web/package-lock.json ./
RUN npm ci --no-audit --no-fund
COPY web/ ./
RUN mkdir -p ../app/src/main/resources && npm run build

FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts gradle.properties ./
COPY gradle/ gradle/
RUN chmod +x gradlew && ./gradlew --version --no-daemon
COPY proto/ proto/
COPY db/ db/
COPY app/ app/
COPY --from=web /src/app/src/main/resources/public/ app/src/main/resources/public/
RUN ./gradlew :app:installDist -x test --no-daemon --console=plain

FROM eclipse-temurin:21-jre
RUN useradd --system --uid 10001 wakeel
COPY --from=build /src/app/build/install/app/ /opt/wakeel/
USER 10001
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75"
EXPOSE 8080 50051
ENTRYPOINT ["/opt/wakeel/bin/app"]
