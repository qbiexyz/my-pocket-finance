package com.qbiexyz.mypocketfinance.market

import com.qbiexyz.mypocketfinance.core.CloseMarket
import kotlinx.serialization.json.*
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

data class TaiwanClose(val symbol: String, val name: String, val date: LocalDate, val priceMinor: Long, val market: CloseMarket)

/** Official whole-market reports. Only the requested date and report type leave the device. */
class TaiwanMarketData internal constructor(
    private val read: (String) -> String,
    private val directory: NameDirectory
) {
    constructor() : this(::download, sharedDirectory)

    /** Empty means the exchange has no published rows for this date. Errors never masquerade as an empty day. */
    fun daily(date: LocalDate, market: CloseMarket): List<TaiwanClose> {
        val day = date.format(DateTimeFormatter.BASIC_ISO_DATE)
        val url = when (market) {
            CloseMarket.TWSE -> "https://www.twse.com.tw/rwd/zh/afterTrading/MI_INDEX?date=$day&type=ALLBUT0999&response=json"
            CloseMarket.TPEX -> "https://www.tpex.org.tw/www/zh-tw/afterTrading/otc?date=${date.toString().replace("-", "%2F")}&type=EW&response=json"
        }
        return decodeReport {
            val report = Json.parseToJsonElement(read(url)).jsonObject
            val status = report["stat"]?.jsonPrimitive?.content ?: invalid()
            if (market == CloseMarket.TWSE && status == "很抱歉，沒有符合條件的資料!") return@decodeReport emptyList()
            if (!status.equals("OK", ignoreCase = true) || report["date"]?.jsonPrimitive?.content != day) invalid()
            val (symbolLabel, nameLabel, priceLabel) = when (market) {
                CloseMarket.TWSE -> Triple("證券代號", "證券名稱", "收盤價")
                CloseMarket.TPEX -> Triple("代號", "名稱", "收盤")
            }
            val tables = report.getValue("tables").jsonArray.map { it.jsonObject }
            val table = tables.singleOrNull { table ->
                val fields = table["fields"] as? JsonArray
                fields?.any { it.jsonPrimitive.content.trim() == symbolLabel } == true &&
                    table["title"]?.jsonPrimitive?.content.orEmpty().contains("每日收盤行情")
            } ?: invalid()
            // The report-level date can echo the query. Independently check the data table's publication date.
            when (market) {
                CloseMarket.TWSE -> {
                    val match = twseTitleDate.find(table.getValue("title").jsonPrimitive.content) ?: invalid()
                    val (year, month, dayOfMonth) = match.destructured
                    if (LocalDate.of(year.toInt() + 1911, month.toInt(), dayOfMonth.toInt()) != date) invalid()
                }
                CloseMarket.TPEX -> {
                    val parts = table.getValue("date").jsonPrimitive.content.split("/")
                    if (parts.size != 3 || LocalDate.of(parts[0].toInt() + 1911, parts[1].toInt(), parts[2].toInt()) != date) invalid()
                }
            }
            val fields = table.getValue("fields").jsonArray.map { it.jsonPrimitive.content.trim() }
            val symbolAt = fields.indexOf(symbolLabel)
            val nameAt = fields.indexOf(nameLabel)
            val priceAt = fields.indexOf(priceLabel)
            if (minOf(symbolAt, nameAt, priceAt) < 0) invalid()
            val rows = table.getValue("data").jsonArray
            val total = table["totalCount"]?.jsonPrimitive?.intOrNull
            if (total != null && total != rows.size) invalid()
            val quotes = linkedMapOf<String, TaiwanClose>()
            for (row in rows) {
                val cells = row.jsonArray
                val symbol = cells[symbolAt].jsonPrimitive.content.trim()
                if (!securityCode.matches(symbol)) continue
                val price = cells[priceAt].jsonPrimitive.content.trim()
                if (price.isEmpty() || price.all { it == '-' } || price == "N/A") continue
                val minor = price.replace(",", "").toBigDecimal().movePointRight(2).longValueExact()
                if (minor == 0L) continue
                val name = cells[nameAt].jsonPrimitive.content.trim()
                if (minor < 0 || name.isEmpty() || name.length > 100) invalid()
                val quote = TaiwanClose(symbol, name, date, minor, market)
                if (quotes.put(symbol, quote) != null) invalid()
            }
            quotes.values.toList()
        }
    }

    /** Run on an IO thread. Names are cached by market, including misses, and can be entered manually while offline. */
    fun lookupName(symbol: String): String? {
        if (!securityCode.matches(symbol)) return null
        offlineName(symbol)?.let { return it }
        var failure: IOException? = null
        for (market in CloseMarket.entries) {
            try {
                directory.names(market) { downloadNames(market) }[symbol]?.let { return it }
            } catch (e: IOException) { failure = e }
        }
        if (failure != null) throw failure
        return null
    }

    private fun downloadNames(market: CloseMarket): Map<String, String> = decodeReport {
        val (url, codeKey, nameKey) = when (market) {
            CloseMarket.TWSE -> Triple("https://openapi.twse.com.tw/v1/exchangeReport/STOCK_DAY_ALL", "Code", "Name")
            CloseMarket.TPEX -> Triple("https://www.tpex.org.tw/openapi/v1/tpex_mainboard_quotes", "SecuritiesCompanyCode", "CompanyName")
        }
        val names = mutableMapOf<String, String>()
        for (entry in Json.parseToJsonElement(read(url)).jsonArray) {
            val row = entry.jsonObject
            val code = row.getValue(codeKey).jsonPrimitive.content.trim()
            val name = row.getValue(nameKey).jsonPrimitive.content.trim()
            if (securityCode.matches(code) && name.isNotEmpty() && name.length <= 100) names[code] = name
        }
        if (names.isEmpty()) invalid()
        names
    }

    internal class NameDirectory {
        private data class Cached(val time: Long, val names: Map<String, String>)
        private val cache = mutableMapOf<CloseMarket, Cached>()

        @Synchronized fun names(market: CloseMarket, fetch: () -> Map<String, String>): Map<String, String> {
            val previous = cache[market]
            if (previous != null && System.nanoTime() - previous.time < TimeUnit.DAYS.toNanos(1)) return previous.names
            return try { fetch().also { cache[market] = Cached(System.nanoTime(), it) } }
            catch (e: IOException) { previous?.names ?: throw e }
        }
    }

    companion object {
        private val securityCode = Regex("[0-9]{4,6}[A-Z]?")
        private val twseTitleDate = Regex("""^(\d+)年\s*(\d+)月\s*(\d+)日""")
        private val sharedDirectory = NameDirectory()
        internal val http by lazy {
            OkHttpClient.Builder().callTimeout(30, TimeUnit.SECONDS)
                .followRedirects(false).followSslRedirects(false).build()
        }
        private const val MAX_REPORT_BYTES = 4L * 1024 * 1024

        fun offlineName(symbol: String): String? = when (symbol) {
            "0050" -> "元大台灣50"
            "009826" -> "貝萊德世界股票"
            else -> null
        }

        internal fun download(url: String): String {
            val request = Request.Builder().url(url).header("Accept", "application/json").build()
            return http.newCall(request).execute().use { response ->
                if (!response.isSuccessful) throw IOException("交易所行情連線失敗（HTTP ${response.code}）")
                val body = response.body ?: invalid()
                val source = body.source()
                if (body.contentLength() > MAX_REPORT_BYTES || source.request(MAX_REPORT_BYTES + 1)) invalid()
                source.readUtf8()
            }
        }

        private fun invalid(): Nothing = throw IOException("交易所行情日期或資料格式不符")
        private inline fun <T> decodeReport(block: () -> T): T =
            try { block() } catch (_: RuntimeException) { invalid() }
    }
}
