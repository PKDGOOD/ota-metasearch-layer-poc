package io.github.pkdgood.metasearchlayer.app.sync

import io.github.pkdgood.metasearchlayer.core.model.PropertyId
import io.github.pkdgood.metasearchlayer.core.model.SupplierId
import org.springframework.core.io.ClassPathResource
import org.springframework.data.redis.core.StringRedisTemplate
import org.springframework.data.redis.core.script.DefaultRedisScript

/** 일정의 Redis 키(07 문서 2절). 형식을 바꾸면 인터페이스 명세 변경이다. */
object SyncKeys {
    fun scorer(sid: SupplierId) = "scorer:{${sid.value}}"

    fun items(sid: SupplierId, stayKey: String) = "items:{${sid.value}}:$stayKey"

    fun cells(sid: SupplierId) = "cells:{${sid.value}}"
}

/** `items`와 `cells`에 대한 Redis 연산. 여러 워커와 인스턴스가 함께 쓰므로 합쳐 하는 일은 Lua로 한다. */
class SyncQueue(private val redis: StringRedisTemplate) {
    private val scheduleScript = script("lua/sync_schedule.lua")

    /**
     * 조합의 숙소를 마감과 함께 넣고 `cells`를 맞춘다(07 문서 10절). 마감이 [NEVER]이면 오지 않는 마감(`+inf`)이다.
     * 이미 있는 숙소의 마감은 기본적으로 그대로 둔다(되돌리기). 일정 계산은 [allowLater]를 켜고 [protectUntilMs]를 줘서
     * 늦어진 마감은 덮고, 기존 마감이 [protectUntilMs]보다 멀 때만 앞당긴다.
     */
    fun schedule(
        sid: SupplierId,
        stayKey: String,
        deadlinesMs: Map<PropertyId, Long>,
        protectUntilMs: Long = NEVER,
        allowLater: Boolean = false,
    ) {
        if (deadlinesMs.isEmpty()) return
        val args = buildList<String> {
            add(stayKey)
            add(deadlineArg(protectUntilMs))
            add(if (allowLater) "1" else "0")
            deadlinesMs.forEach { (id, deadline) ->
                add(deadlineArg(deadline))
                add(id.value)
            }
        }
        redis.execute(scheduleScript, listOf(SyncKeys.cells(sid), SyncKeys.items(sid, stayKey)), *args.toTypedArray())
    }

    private fun deadlineArg(deadlineMs: Long) = if (deadlineMs == NEVER) "+inf" else deadlineMs.toString()

    /** 마감이 [nowMs] 이전인 조합 중 가장 이른 것. 없으면 null. */
    fun dueCell(sid: SupplierId, nowMs: Long): String? =
        redis.opsForZSet().rangeByScore(SyncKeys.cells(sid), Double.NEGATIVE_INFINITY, nowMs.toDouble(), 0, 1)
            ?.firstOrNull()

    /** 조합의 `items`에서 마감이 이른 순으로 [count]개를 꺼낸다. 여러 워커가 불러도 겹치지 않는다. */
    fun pop(sid: SupplierId, stayKey: String, count: Int): List<PropertyId> {
        val popped = redis.execute(
            popScript,
            listOf(SyncKeys.cells(sid), SyncKeys.items(sid, stayKey)),
            stayKey,
            count.toString(),
        )
        return popped.orEmpty().map { PropertyId(it.toString()) }
    }

    /** 꺼낸 숙소를 [dueMs] 마감으로 다시 넣는다. 이미 들어와 있으면 그대로 둔다. */
    fun requeue(sid: SupplierId, stayKey: String, propertyIds: List<PropertyId>, dueMs: Long) =
        schedule(sid, stayKey, propertyIds.associateWith { dueMs })

    /** `cells`에 올라 있는 조합 키 */
    fun scheduledStays(sid: SupplierId): Set<String> =
        redis.opsForZSet().range(SyncKeys.cells(sid), 0, -1).orEmpty()

    /** 조합의 `items`와 `cells` 항목을 지운다. */
    fun drop(sid: SupplierId, stayKey: String) {
        redis.delete(SyncKeys.items(sid, stayKey))
        redis.opsForZSet().remove(SyncKeys.cells(sid), stayKey)
    }

    companion object {
        /** 오지 않는 마감 */
        const val NEVER = Long.MAX_VALUE
    }

    private val popScript = DefaultRedisScript<List<*>>().apply {
        setLocation(ClassPathResource("lua/sync_pop.lua"))
        @Suppress("UNCHECKED_CAST")
        setResultType(List::class.java as Class<List<*>>)
    }

    private fun script(path: String) = DefaultRedisScript<Long>().apply {
        setLocation(ClassPathResource(path))
        resultType = Long::class.java
    }
}
