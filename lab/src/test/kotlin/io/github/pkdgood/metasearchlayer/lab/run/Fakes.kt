package io.github.pkdgood.metasearchlayer.lab.run

/** 시간이 `sleep`으로만 흐르는 시계 */
class VirtualPause(var now: Long = 1_800_000_000_000) : Pause {
    val sleeps = mutableListOf<Long>()

    override fun nowMs() = now

    override fun sleep(ms: Long) {
        sleeps += ms
        now += ms
    }
}

/** 명령을 기록만 하고 정해 둔 결과를 돌려준다. `start`한 프로세스는 `processMs` 동안 살아 있다. */
class FakeCommands(
    private val pause: VirtualPause,
    private val processMs: Long = 0,
    private val processExit: Int = 0,
    private val answer: (List<String>) -> CommandResult = { CommandResult(0, "") },
) : CommandRunner {
    val ran = mutableListOf<Pair<List<String>, Map<String, String>>>()
    val started = mutableListOf<List<String>>()
    var destroyed = 0

    override fun run(command: List<String>, env: Map<String, String>): CommandResult {
        ran += command to env
        return answer(command)
    }

    override fun start(command: List<String>, env: Map<String, String>): RunningProcess {
        started += command
        val endAt = pause.nowMs() + processMs
        return object : RunningProcess {
            override fun isAlive() = pause.nowMs() < endAt && destroyed == 0

            override fun destroy() {
                destroyed++
            }

            override fun waitFor(): Int {
                if (pause.now < endAt) pause.now = endAt
                return processExit
            }

            override fun waitFor(timeoutMs: Long): Boolean {
                if (destroyed > 0) return true
                if (pause.now + timeoutMs >= endAt) {
                    if (pause.now < endAt) pause.now = endAt
                    return true
                }
                pause.now += timeoutMs
                return false
            }
        }
    }
}

class FakeAdmin : AdminApi {
    val calls = mutableListOf<String>()
    val times = mutableListOf<Pair<Long, String>>()
    var clock: (() -> Long)? = null
    var failOn: ((String) -> Boolean)? = null

    override fun reset() {
        calls += "reset"
    }

    override fun chaos(sid: String, body: Map<String, Any>) {
        if (failOn?.invoke("chaos $sid $body") == true) throw LabRunException("admin 실패")
        calls += "chaos $sid $body"
        clock?.let { times += it() to "chaos $sid $body" }
    }
}
