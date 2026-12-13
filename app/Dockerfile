# Build the app, then run it as a non-root user.
# Java 21 for both stages: the app targets Java 17 bytecode
# (maven.compiler.release=17), which JDK 21 compiles fine, and Java 21
# matches the Jenkins agent and SonarQube runtimes.
# Maven is pinned to an exact patch (3.9.11): the floating 3.9 tag
# moves under the build.
FROM maven:3.9.11-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B clean package -DskipTests=false

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
# Fixed UID/GID 10001 so the Kubernetes securityContext (runAsUser:
# 10001 in k8s/deployment.yaml) matches the user inside the image. A
# system user without a fixed ID would get a different UID and the
# pod would run as an ID that owns nothing in the image.
RUN addgroup -S -g 10001 appgroup && adduser -S -u 10001 appuser -G appgroup
COPY --from=build /app/target/register-app-1.0.0.jar app.jar
USER appuser
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
  CMD wget -qO- http://localhost:8080/health || exit 1
ENTRYPOINT ["java", "-jar", "app.jar"]
