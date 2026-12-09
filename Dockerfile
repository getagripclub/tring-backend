FROM eclipse-temurin:25-jdk AS build
WORKDIR /workspace
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle/ gradle/
COPY src/ src/
RUN ./gradlew --no-daemon bootJar && cp build/libs/*-SNAPSHOT.jar /tring.jar

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /tring.jar /app/tring.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-Duser.timezone=UTC", "-jar", "/app/tring.jar"]
