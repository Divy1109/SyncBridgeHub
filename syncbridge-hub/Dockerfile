# Runtime image (docs/19 §4.3): the Spring Boot jar from `./mvnw -DskipTests package` on a JRE, as a non-root user.
# Docker's official image through AWS's mirror (same digest as on Docker Hub): GitHub's runners hit Docker Hub's
# anonymous pull limit (429) on 17 Dec 2026.
FROM public.ecr.aws/docker/library/eclipse-temurin:21-jre-noble

# The base image lags Ubuntu's security fixes (CVE-2026-136270 in glibc on 16 Dec 2026); take them at build time.
RUN apt-get update && apt-get upgrade -y --no-install-recommends && rm -rf /var/lib/apt/lists/*
RUN groupadd --system app && useradd --system --gid app --no-create-home --shell /usr/sbin/nologin app
WORKDIR /app
COPY target/syncbridge-hub-*.jar /app/app.jar

USER app
EXPOSE 8080 8081
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "/app/app.jar"]
