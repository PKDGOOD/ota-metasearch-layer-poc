package io.github.pkdgood.metasearchlayer.app.support

import org.springframework.boot.test.context.SpringBootTest
import org.springframework.test.context.DynamicPropertyRegistry
import org.springframework.test.context.DynamicPropertySource
import org.testcontainers.containers.GenericContainer
import org.testcontainers.kafka.KafkaContainer

/**
 * Redis나 Kafka가 필요한 테스트가 상속하는 베이스(00 문서의 테스트 규칙).
 *
 * 컨테이너는 테스트 JVM에서 한 번만 띄워 모든 테스트가 나눠 쓰고, JVM이 끝날 때 Testcontainers가 정리한다.
 * 테스트끼리 키와 토픽이 겹치지 않게 각 테스트가 고유한 이름을 쓴다.
 * 이미지 태그는 deploy/compose.yaml과 같게 둔다.
 */
@SpringBootTest
abstract class IntegrationTestBase {
    companion object {
        private val redis: GenericContainer<*> =
            GenericContainer("redis:8.10.3").withExposedPorts(6379).apply { start() }

        private val kafka: KafkaContainer =
            KafkaContainer("apache/kafka:4.3.2").apply { start() }

        @JvmStatic
        @DynamicPropertySource
        fun containerProperties(registry: DynamicPropertyRegistry) {
            registry.add("spring.data.redis.host") { redis.host }
            registry.add("spring.data.redis.port") { redis.getMappedPort(6379) }
            registry.add("spring.kafka.bootstrap-servers") { kafka.bootstrapServers }
        }
    }
}
