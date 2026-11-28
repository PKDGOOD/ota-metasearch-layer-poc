# 저장소 루트를 빌드 컨텍스트로 쓴다: docker build -f deploy/mock-supplier.Dockerfile .
# 베이스 이미지는 00 문서의 규칙으로 고른 Java 25(LTS) 공식 이미지(2026-11-29 확인).
FROM eclipse-temurin:25.0.5_8-jdk-noble AS build
WORKDIR /src
COPY gradlew settings.gradle.kts build.gradle.kts ./
COPY gradle gradle
COPY core core
COPY app app
COPY mock-supplier mock-supplier
COPY lab lab
RUN ./gradlew --no-daemon :mock-supplier:bootJar

FROM eclipse-temurin:25.0.5_8-jre-noble
COPY --from=build /src/mock-supplier/build/libs/mock-supplier-*.jar /opt/app.jar
COPY deploy/entrypoint.sh deploy/healthcheck.sh /opt/
# 힙은 컨테이너 메모리(호스트 8GB 남짓)에 맞춰 제한한다. 바꾸려면 JAVA_OPTS를 덮어쓴다.
ENV JAVA_OPTS="-Xms256m -Xmx768m"
EXPOSE 8081
ENTRYPOINT ["/opt/entrypoint.sh"]
