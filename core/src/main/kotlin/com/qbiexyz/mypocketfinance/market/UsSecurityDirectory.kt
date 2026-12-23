package com.qbiexyz.mypocketfinance.market

import com.qbiexyz.mypocketfinance.core.InvestmentEvent
import com.qbiexyz.mypocketfinance.core.UsInvestments
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.concurrent.TimeUnit

data class UsSecurityName(val symbol: String, val name: String)

/** Directory queries stay on-device. The only network request retrieves the full public symbol list. */
class UsSecurityDirectory(listed: Map<String, String>, events: List<InvestmentEvent>) {
    private val owned = buildMap {
        for (event in events) if (event.us != null && event.symbol.isNotEmpty()) {
            putIfAbsent(event.symbol, "")
            if (event.name.isNotBlank() && event.name != event.symbol) put(event.symbol, event.name)
        }
    }
    private val official = listed
    // Stable tie order is shared by every keystroke. Each rank can retain at most five results.
    private val searchOrder = (owned.keys + popular.keys + listed.keys).sortedWith(
        compareByDescending<String> { it in owned }.thenByDescending { it in popular }.thenBy { it })

    fun exact(ticker: String): UsSecurityName? {
        val symbol = ticker.trim().uppercase(Locale.ROOT)
        if (symbol !in owned && symbol !in popular && symbol !in official) return null
        val name = owned[symbol]?.takeIf(String::isNotBlank) ?: popular[symbol] ?: official[symbol].orEmpty()
        return UsSecurityName(symbol, name)
    }

    fun matches(input: String): List<UsSecurityName> {
        val term = input.trim()
        if (term.isEmpty()) return emptyList()
        val ticker = term.uppercase(Locale.ROOT)
        val buckets = Array(5) { ArrayList<String>(resultLimit) }
        for (symbol in searchOrder) {
            val rank = when {
                symbol == ticker -> 0
                hasName(symbol) { it.equals(term, ignoreCase = true) } -> 1
                symbol.startsWith(ticker) -> 2
                hasName(symbol) { it.startsWith(term, ignoreCase = true) } -> 3
                buckets[4].size < resultLimit && hasName(symbol) { it.contains(term, ignoreCase = true) } -> 4
                else -> continue
            }
            if (buckets[rank].size < resultLimit) buckets[rank].add(symbol)
        }
        val results = ArrayList<UsSecurityName>(resultLimit)
        for (bucket in buckets) for (symbol in bucket) {
            results.add(checkNotNull(exact(symbol)))
            if (results.size == resultLimit) return results
        }
        return results
    }

    private inline fun hasName(symbol: String, matches: (String) -> Boolean): Boolean =
        owned[symbol]?.let(matches) == true || popular[symbol]?.let(matches) == true || official[symbol]?.let(matches) == true

    companion object {
        private const val resultLimit = 5
        private val popular = mapOf(
            "NVDA" to "NVIDIA（輝達）", "AAPL" to "Apple（蘋果）", "MSFT" to "Microsoft（微軟）",
            "TSM" to "Taiwan Semiconductor Manufacturing（台積電 ADR）", "TSLA" to "Tesla（特斯拉）",
            "AMZN" to "Amazon（亞馬遜）", "GOOGL" to "Alphabet A（Google 谷歌）",
            "GOOG" to "Alphabet C（Google 谷歌）", "META" to "Meta Platforms（臉書）",
            "AMD" to "Advanced Micro Devices（超微）", "AVGO" to "Broadcom（博通）",
            "VOO" to "Vanguard S&P 500 ETF（標普500）", "VTI" to "Vanguard Total Stock Market ETF（美國全市場）",
            "VT" to "Vanguard Total World Stock ETF（全球股票）", "QQQ" to "Invesco QQQ Trust（那斯達克100）",
            "SPY" to "SPDR S&P 500 ETF Trust（標普500）"
        )
        private const val url = "https://www.nasdaqtrader.com/dynamic/SymDir/nasdaqtraded.txt"
        private const val maxBytes = 4L * 1024 * 1024

        internal fun parse(text: String): Map<String, String> {
            val lines = text.lineSequence().filter(String::isNotBlank).iterator()
            if (!lines.hasNext()) throw IOException("美股名錄空白")
            val fields = lines.next().trimStart('\uFEFF').split('|')
            val symbol = fields.indexOf("Symbol")
            val name = fields.indexOf("Security Name")
            val test = fields.indexOf("Test Issue")
            if (minOf(symbol, name, test) < 0) throw IOException("美股名錄欄位不符")
            val records = mutableMapOf<String, String>()
            while (lines.hasNext()) {
                val line = lines.next()
                if (line.startsWith("File Creation Time:") && !lines.hasNext() && records.isNotEmpty()) return records
                val row = line.split('|')
                if (row.size != fields.size) throw IOException("美股名錄不完整")
                val label = row[name].trim()
                if (row[test] == "N" && UsInvestments.validSymbol(row[symbol]) && label.isNotEmpty()) {
                    records[row[symbol]] = label.take(100).trimEnd()
                }
            }
            throw IOException("美股名錄不完整")
        }

        fun cached(file: File): Map<String, String> = try {
            if (file.length() in 1..maxBytes) parse(file.readText()) else emptyMap()
        } catch (_: IOException) { emptyMap() }

        @Synchronized fun refresh(file: File): Map<String, String> {
            if (System.currentTimeMillis() - file.lastModified() in 0 until TimeUnit.DAYS.toMillis(7)) {
                val existing = cached(file)
                if (existing.isNotEmpty()) return existing
            }
            val request = Request.Builder().url(url).build()
            val text = TaiwanMarketData.http.newCall(request).execute().use { response ->
                val body = response.body
                if (!response.isSuccessful || body == null || body.source().request(maxBytes + 1)) throw IOException("無法更新美股名錄")
                body.string()
            }
            val records = parse(text)
            val temp = File.createTempFile("us-symbols-", ".tmp", file.parentFile)
            try {
                temp.writeText(text)
                Files.move(temp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } finally { temp.delete() }
            return records
        }
    }
}
