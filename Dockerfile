FROM maven:3.9-eclipse-temurin-21-alpine AS build
COPY . /app
RUN mvn -B -ntp -f /app/pom.xml package -DskipTests

FROM eclipse-temurin:21-jre-alpine
COPY --from=build /app/target/*.jar /app.jar
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "/app.jar"]
