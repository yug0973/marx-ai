package com.jarvis.assistant.device

import android.content.Context
import android.provider.ContactsContract
import android.telephony.PhoneNumberUtils
import android.telephony.TelephonyManager
import com.jarvis.assistant.data.MemoryDao
import java.util.Locale

data class Contact(val id: Long, val name: String, val numbers: List<String>, val starred: Boolean)

sealed class Resolution {
    data class Found(val contact: Contact, val number: String, val confidence: Double) : Resolution()
    data class Ambiguous(val candidates: List<Contact>) : Resolution()
    data object NotFound : Resolution()
}

/**
 * Turns "Rahul", "dad", "Priya S", "+91 98…" into one contact + number.
 * Order: raw number → user-approved alias in memory ("dad" → "Rajesh Sharma") → fuzzy name match.
 */
class ContactResolver(private val context: Context, private val memory: MemoryDao) {

    fun all(): List<Contact> {
        val map = LinkedHashMap<Long, Contact>()
        val projection = arrayOf(
            ContactsContract.CommonDataKinds.Phone.CONTACT_ID,
            ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME_PRIMARY,
            ContactsContract.CommonDataKinds.Phone.NUMBER,
            ContactsContract.CommonDataKinds.Phone.STARRED,
        )
        context.contentResolver.query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI, projection, null, null, null)?.use { c ->
            while (c.moveToNext()) {
                val id = c.getLong(0); val name = c.getString(1) ?: continue; val num = c.getString(2) ?: continue
                val prev = map[id]
                val normalized = normalize(num)
                map[id] = if (prev == null) Contact(id, name, listOf(normalized), c.getInt(3) == 1)
                else if (normalized in prev.numbers) prev else prev.copy(numbers = prev.numbers + normalized)
            }
        }
        return map.values.toList()
    }

    suspend fun resolve(query: String): Resolution {
        val q = query.trim()
        if (q.count { it.isDigit() } >= 6 && q.all { it.isDigit() || it in "+-() " }) {
            val n = normalize(q)
            val match = all().firstOrNull { c -> c.numbers.any { samePhone(it, n) } }
            return Resolution.Found(match ?: Contact(-1, q, listOf(n), false), n, 1.0)
        }
        val alias = memory.get("contact:${q.lowercase(Locale.ROOT)}")?.value
        val target = alias ?: q
        val contacts = all()
        val scored = contacts.map { it to score(target, it.name) }.filter { it.second >= 0.55 }.sortedByDescending { it.second }
        if (scored.isEmpty()) return Resolution.NotFound
        val best = scored.first()
        val close = scored.filter { it.second >= best.second - 0.08 }
        if (close.size > 1 && best.second < 0.99) return Resolution.Ambiguous(close.take(5).map { it.first })
        if (close.size > 1 && close.count { it.second >= 0.99 } > 1) return Resolution.Ambiguous(close.take(5).map { it.first })
        return Resolution.Found(best.first, best.first.numbers.first(), if (alias != null) 1.0 else best.second)
    }

    fun findByNumber(number: String): Contact? {
        return all().firstOrNull { c -> c.numbers.any { samePhone(it, number) } }
    }

    @Suppress("DEPRECATION")
    private fun samePhone(a: String, b: String): Boolean =
        if (android.os.Build.VERSION.SDK_INT >= 31) PhoneNumberUtils.areSamePhoneNumber(a, b, countryIso().lowercase(Locale.ROOT))
        else PhoneNumberUtils.compare(a, b)

    fun countryIso(): String {
        val tm = context.getSystemService(TelephonyManager::class.java)
        return (tm?.networkCountryIso?.takeIf { it.isNotBlank() } ?: tm?.simCountryIso ?: Locale.getDefault().country).uppercase(Locale.ROOT)
    }

    /** E.164 when possible (+919812345678); falls back to digits. */
    fun normalize(raw: String): String =
        PhoneNumberUtils.formatNumberToE164(raw, countryIso()) ?: raw.filter { it.isDigit() || it == '+' }

    companion object {
        /** 1.0 exact, high for prefix / token matches, otherwise similarity. */
        fun score(query: String, name: String): Double {
            val q = query.lowercase(Locale.ROOT).trim(); val n = name.lowercase(Locale.ROOT).trim()
            if (q == n) return 1.0
            val nTokens = n.split(' ', '.', '-').filter { it.isNotBlank() }
            val qTokens = q.split(' ').filter { it.isNotBlank() }
            if (qTokens.all { qt -> nTokens.any { it == qt } }) return 0.95 - 0.02 * (nTokens.size - qTokens.size).coerceAtLeast(0)
            if (qTokens.all { qt -> nTokens.any { it.startsWith(qt) } }) return 0.85
            return similarity(q, n) * 0.9
        }

        private fun similarity(a: String, b: String): Double {
            if (a.isEmpty() || b.isEmpty()) return 0.0
            val d = Array(a.length + 1) { IntArray(b.length + 1) }
            for (i in 0..a.length) d[i][0] = i
            for (j in 0..b.length) d[0][j] = j
            for (i in 1..a.length) for (j in 1..b.length) {
                d[i][j] = minOf(d[i - 1][j] + 1, d[i][j - 1] + 1, d[i - 1][j - 1] + if (a[i - 1] == b[j - 1]) 0 else 1)
            }
            return 1.0 - d[a.length][b.length].toDouble() / maxOf(a.length, b.length)
        }
    }
}
