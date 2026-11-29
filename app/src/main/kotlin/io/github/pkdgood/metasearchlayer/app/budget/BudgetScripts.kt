package io.github.pkdgood.metasearchlayer.app.budget

import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.script.DefaultRedisScript

/** 공통 함수(`budget_common.lua`)를 앞에 붙여 스크립트 하나로 만든다. Redis 스크립트는 다른 파일을 불러오지 못한다. */
internal object BudgetScripts {
    fun load(name: String): DefaultRedisScript<List<*>> =
        DefaultRedisScript(read("budget_common.lua") + "\n" + read(name), List::class.java)

    private fun read(name: String): String =
        ClassPathResource("lua/$name").inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
}
