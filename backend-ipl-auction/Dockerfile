# =============================================================================
# Stage 1: Build
# =============================================================================
FROM maven:3.9-eclipse-temurin-21-alpine AS builder

WORKDIR /build

# Copy pom first for better layer caching (deps only re-download when pom changes)
COPY pom.xml .
RUN mvn dependency:go-offline -B

# Copy source and build the JAR
COPY src ./src
RUN mvn package -DskipTests -B

# =============================================================================
# Stage 2: Run
# =============================================================================
FROM eclipse-temurin:21-jre-alpine

WORKDIR /app

# Create non-root user for security
RUN addgroup -g 1001 -S appgroup && adduser -u 1001 -S appuser -G appgroup
USER appuser

# Copy the built JAR from builder stage
COPY --from=builder /build/target/backend-ipl-auction-0.0.1-SNAPSHOT.jar app.jar

# Render (and many PaaS) set PORT at runtime. Default to 8080 for local runs.
ENV PORT=8080
EXPOSE 8080

# Use PORT so the app listens on the port Render assigns
CMD ["sh", "-c", "java -Dserver.port=${PORT} -jar app.jar"]
