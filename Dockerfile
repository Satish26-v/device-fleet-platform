# Build stage: JDK 21 + Maven, tests run in CI; image build just packages.
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -q -B package -DskipTests

# Runtime stage: the PostgreSQL/JDBC and Jedis dependencies are pure Java,
# so a plain JRE image suffices.
FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /app/target/device-fleet-platform-1.0.0.jar app.jar
EXPOSE 8080
ENV PORT=8080
# FLEET_API_TOKEN must be supplied at run time for write endpoints.
ENTRYPOINT ["java", "-jar", "app.jar"]
