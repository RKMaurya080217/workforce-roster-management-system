# Step 1: Build the application with official Maven & OpenJDK 17
FROM maven:3.9.6-eclipse-temurin-17 AS builder
WORKDIR /app

# Copy pom.xml and source code
COPY pom.xml .
COPY src ./src

# Package production executable JAR (tests skipped during image build)
RUN mvn clean package -DskipTests=true

# Step 2: Production JRE 17 Runtime (Ubuntu 24.04 Noble) with fonts and Tesseract 5.3.x libs matching Tess4J 5.11.0
FROM eclipse-temurin:17-jre-noble
WORKDIR /app

# Install fontconfig, DejaVu TrueType fonts, and Tesseract 5.3.x / Leptonica runtime libs for Tess4J (JNA)
# plus tesseract-ocr CLI / eng traineddata for image health & toolchain verification.
RUN apt-get update -y -o Acquire::Retries=3 -o Acquire::http::Timeout=20 && \
    DEBIAN_FRONTEND=noninteractive apt-get install -y --no-install-recommends -o Acquire::Retries=3 -o Acquire::http::Timeout=20 \
        fontconfig \
        fonts-dejavu-core \
        libgomp1 \
        liblept5 \
        libtesseract5 \
        tesseract-ocr \
        tesseract-ocr-eng && \
    ARCH_DIR="/usr/lib/$(uname -m)-linux-gnu" && \
    ln -sf "$ARCH_DIR/libtesseract.so.5" "$ARCH_DIR/libtesseract.so" && \
    ln -sf "$ARCH_DIR/liblept.so.5" "$ARCH_DIR/libleptonica.so" && \
    ln -sf "$ARCH_DIR/liblept.so.5" "$ARCH_DIR/liblept.so" && \
    ldconfig && \
    test -e "$ARCH_DIR/libtesseract.so" && \
    test -e "$ARCH_DIR/libleptonica.so" && \
    tesseract --version && \
    tesseract --list-langs 2>&1 | grep -Eq '(^|[[:space:]])eng([[:space:]]|$)' && \
    apt-get clean && \
    rm -rf /var/lib/apt/lists/*

# Copy the built JAR from builder stage
COPY --from=builder /app/target/weekly-roster-management-system-1.0.0.jar app.jar

# Container-aware JVM memory & CPU optimization with Asia/Kolkata (IST) timezone
ENV TZ="Asia/Kolkata"
ENV JAVA_OPTS="-Duser.timezone=Asia/Kolkata -Djava.awt.headless=true -XX:+UseSerialGC -XX:MaxRAMPercentage=65.0 -XX:InitialRAMPercentage=25.0 -XX:MinRAMPercentage=25.0 -XX:+ExitOnOutOfMemoryError -Djava.security.egd=file:/dev/./urandom"

# Default container port
EXPOSE 8080

# Launch Spring Boot with dynamic Railway $PORT resolution
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -Dserver.port=${PORT:-8080} -jar app.jar"]
