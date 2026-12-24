FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn -B clean package
FROM eclipse-temurin:17-jre
WORKDIR /app
COPY --from=build /app/target/shotmap.jar shotmap.jar
ENV HOST=0.0.0.0 PORT=10000
EXPOSE 10000
CMD ["java","-XX:MaxRAMPercentage=60","-jar","shotmap.jar"]
