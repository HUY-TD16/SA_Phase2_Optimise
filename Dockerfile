FROM eclipse-temurin:21-jdk AS build
WORKDIR /workspace

COPY .mvn/ .mvn/
COPY mvnw pom.xml ./
RUN chmod +x mvnw && ./mvnw dependency:go-offline -B
COPY src/ src/
RUN ./mvnw clean package -DskipTests

FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 1001 cinema
COPY --from=build /workspace/target/*.jar app.jar

USER cinema
EXPOSE 8080
ENV MALLOC_ARENA_MAX=2
ENV JAVA_OPTS="-XX:+UseContainerSupport -XX:MaxRAMPercentage=75.0 -XX:MaxMetaspaceSize=160m -XX:MaxDirectMemorySize=128m -XX:+UseG1GC -XX:G1PeriodicGCInterval=15000 -XX:+G1PeriodicGCInvokesConcurrent -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
