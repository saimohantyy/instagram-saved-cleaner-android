package dev.saimohanty.instagramsavedcleaner

import org.json.JSONObject

/** Single source of truth for an active run, shared by Activity + Service.
 *  Pure transition logic in [RunMachine] is unit-tested. */
object RunMachine {
    enum class Phase { IDLE, RUNNING, PAUSED, DONE, CANCELLED, BLOCKED, ERROR }
    fun next(phase: Phase, event: String): Phase = when (event) {
        "started" -> Phase.RUNNING
        "paused" -> if (phase == Phase.RUNNING) Phase.PAUSED else phase
        "resumed" -> if (phase == Phase.PAUSED || phase == Phase.BLOCKED) Phase.RUNNING else phase
        "finished" -> Phase.DONE
        "cancelled" -> Phase.CANCELLED
        "blocked" -> Phase.BLOCKED
        "error" -> Phase.ERROR
        else -> phase
    }
    fun isActive(phase: Phase) = phase == Phase.RUNNING || phase == Phase.PAUSED || phase == Phase.BLOCKED
    fun isTerminal(phase: Phase) =
        phase == Phase.DONE || phase == Phase.CANCELLED || phase == Phase.ERROR
}

object RunState {
    var phase: RunMachine.Phase = RunMachine.Phase.IDLE
    var done = 0
    var total = 0
    var status = ""
    private val listeners = mutableListOf<(JSONObject) -> Unit>()
    fun addListener(l: (JSONObject) -> Unit) { if (!listeners.contains(l)) listeners.add(l) }
    fun removeListener(l: (JSONObject) -> Unit) { listeners.remove(l) }
    fun onEvent(msg: JSONObject) {
        val type = msg.optString("type")
        phase = RunMachine.next(phase, type)
        if (msg.has("done")) done = msg.optInt("done")
        if (msg.has("total")) total = msg.optInt("total")
        if (type == "status" || type == "blocked") status = msg.optString("text", msg.optString("reason"))
        if (type == "started") { done = 0; total = 0; status = "Unsaving..." }
        listeners.toList().forEach { it(msg) }
    }
    val active get() = RunMachine.isActive(phase)
}
