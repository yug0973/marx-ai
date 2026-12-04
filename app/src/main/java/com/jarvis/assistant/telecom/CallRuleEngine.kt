package com.jarvis.assistant.telecom

import com.jarvis.assistant.data.CallAction
import com.jarvis.assistant.data.CallMatch
import com.jarvis.assistant.data.CallRuleEntity
import com.jarvis.assistant.device.Contact
import java.time.LocalDateTime

data class CallDecision(val action: CallAction, val rule: CallRuleEntity?)

/** Pure rule evaluation, unit-testable. First matching enabled rule (by priority) wins. */
object CallRuleEngine {
    fun evaluate(rules: List<CallRuleEntity>, number: String, contact: Contact?, now: LocalDateTime = LocalDateTime.now()): CallDecision {
        for (r in rules.filter { it.enabled }.sortedWith(compareBy({ it.priority }, { it.id }))) {
            if (!inWindow(r, now)) continue
            val matches = when (r.match) {
                CallMatch.EVERYONE -> true
                CallMatch.CONTACTS -> contact != null
                CallMatch.STARRED -> contact?.starred == true
                CallMatch.UNKNOWN -> contact == null
                CallMatch.SPECIFIC -> r.matchValue.split(',').map { it.trim().lowercase() }.filter { it.isNotEmpty() }.any { v ->
                    (contact != null && contact.name.lowercase().contains(v)) ||
                        (v.any { it.isDigit() } && number.filter { it.isDigit() }.endsWith(v.filter { it.isDigit() }.takeLast(10)))
                }
            }
            if (matches) return CallDecision(r.action, r)
        }
        return CallDecision(CallAction.ALLOW, null)
    }

    fun inWindow(r: CallRuleEntity, now: LocalDateTime): Boolean {
        val dayBit = 1 shl (now.dayOfWeek.value - 1)
        if (r.daysMask and dayBit == 0) return false
        if (r.startMinute == r.endMinute) return true
        val m = now.hour * 60 + now.minute
        return if (r.startMinute < r.endMinute) m in r.startMinute until r.endMinute
        else m >= r.startMinute || m < r.endMinute // overnight window, e.g. 22:00–07:00
    }
}
