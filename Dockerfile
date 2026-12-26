# One file for every Spring Boot module: docker build --build-arg MODULE=migrator .
FROM eclipse-temurin:21-jdk-alpine-3.23 AS build
ARG MODULE=scheduler
WORKDIR /src
COPY . .
RUN --mount=type=cache,target=/root/.m2 \
    sh ./mvnw -B -ntp -q -pl "$MODULE" -am package -DskipTests \
    && mv "$MODULE"/target/"$MODULE"-*-exec.jar /app.jar

FROM eclipse-temurin:21-jre-alpine-3.23
RUN adduser -D -H app
USER app
COPY --from=build /app.jar /app.jar
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=60 -XX:+UseSerialGC -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "-jar", "/app.jar"]
