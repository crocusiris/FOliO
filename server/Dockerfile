# syntax=docker/dockerfile:1

FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /build
COPY pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY src src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:21-jre
# yt-dlp 的 YouTube 提取器需要 JavaScript 运行时。
COPY --from=node:22-bookworm-slim /usr/local/bin/node /usr/local/bin/node
# ffmpeg 负责切音频和抽关键帧，tesseract 做中英文 OCR，yt-dlp 用于导入在线视频链接。
RUN apt-get update \
    && apt-get install -y --no-install-recommends \
        ffmpeg tesseract-ocr tesseract-ocr-chi-sim tesseract-ocr-eng python3 curl ca-certificates \
    && rm -rf /var/lib/apt/lists/* \
    && curl -fsSL https://github.com/yt-dlp/yt-dlp/releases/latest/download/yt-dlp -o /usr/local/bin/yt-dlp \
    && chmod a+rx /usr/local/bin/yt-dlp \
    && node --version && yt-dlp --version && ffprobe -version \
    && useradd --system --create-home folio

WORKDIR /app
COPY --from=build /build/target/folio-server-*.jar app.jar
USER folio

ENV SERVER_ADDRESS=0.0.0.0 \
    MANAGEMENT_ADDRESS=0.0.0.0 \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75"
EXPOSE 9090 9091
HEALTHCHECK --interval=15s --timeout=3s --start-period=60s --retries=5 \
    CMD curl -fsS http://127.0.0.1:9091/actuator/health || exit 1
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
