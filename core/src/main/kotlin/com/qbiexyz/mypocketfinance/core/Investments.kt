package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import java.math.RoundingMode
import java.time.LocalDate

@Serializable enum class InvestmentKind { BUY, SELL, DIVIDEND, QUOTE, DEPOSIT, WITHDRAW }

/** Whole shares. A US event carries its execution price in USD cents and a separate TWD settlement. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class InvestmentEvent(
    val id: String, val date: String, val kind: InvestmentKind,
    val symbol: String = "", val name: String = "", val shares: Long = 0L, val priceMinor: Long = 0L,
    val amountMinor: Long = 0L, val feeMinor: Long = 0L, val taxMinor: Long = 0L,
    val bankAccountId: String? = null,
    val settlementDate: String? = null,
    // Existing fills retain their original settlement and serialized reconciliation fingerprint.
    @EncodeDefault(EncodeDefault.Mode.NEVER) val wholeDollarGross: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val autoSettlement: Boolean = false,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val us: UsTradeDetails? = null
) {
    /** Direct bank settlement may post after the trade. Position cost and share count follow the trade date. */
    val cashDate: String get() = settlementDate ?: date
}

data class InvestmentPosition(
    val symbol: String, val name: String, val shares: Long, val costMinor: Long?,
    val realizedMinor: Long?, val dividendsMinor: Long, val priceMinor: Long?, val priceDate: String?,
    val marketValueMinor: Long?, val unrealizedMinor: Long?, val totalGainMinor: Long?,
    val priceSource: String? = null, val us: UsPositionDetails? = null,
    val stats: TradeStats = TradeStats()
)

data class Portfolio(val positions: List<InvestmentPosition>, val brokerCashMinor: Long) {
    val securitiesValueMinor: Long? = if (positions.any { it.marketValueMinor == null }) null
        else positions.fold(0L) { sum, position -> Math.addExact(sum, requireNotNull(position.marketValueMinor)) }
    val totalValueMinor: Long? = securitiesValueMinor?.let { Math.addExact(it, brokerCashMinor) }
}

object Investments {
    internal val taiwanSymbol = Regex("[0-9]{4,6}[A-Z]?")
    private val dateFormat = Regex("[0-9]{4}-[0-9]{2}-[0-9]{2}")

    /** Gross execution value in the trade currency, using the fill's original rounding rule. */
    internal fun tradeGrossMinor(event: InvestmentEvent): Long {
        val exact = Math.multiplyExact(event.shares, event.priceMinor)
        return if (event.wholeDollarGross) exact - exact % 100L else exact
    }

    /** Signed change at the selected settlement account. Deposits and withdrawals use the bank perspective. */
    fun settlementMinor(event: InvestmentEvent): Long = with(event) {
        when (kind) {
            InvestmentKind.DEPOSIT -> -amountMinor
            InvestmentKind.WITHDRAW, InvestmentKind.DIVIDEND -> amountMinor
            InvestmentKind.QUOTE -> 0L
            InvestmentKind.BUY, InvestmentKind.SELL -> {
                if (us != null) {
                    val confirmed = us.settledTwdMinor ?: 0L
                    if (kind == InvestmentKind.BUY) Math.negateExact(confirmed) else confirmed
                } else {
                    val gross = tradeGrossMinor(event)
                    val fees = Math.addExact(feeMinor, taxMinor)
                    if (kind == InvestmentKind.BUY) -Math.addExact(gross, fees) else Math.subtractExact(gross, fees)
                }
            }
        }
    }

    fun bankChange(event: InvestmentEvent): Long = if (event.bankAccountId == null) 0L else settlementMinor(event)

    fun portfolio(snapshot: LedgerSnapshot, asOf: LocalDate? = null): Portfolio {
        val banks = snapshot.accounts.filter { it.kind == AccountKind.BANK }.map { it.id }.toSet()
        val cutoff = asOf?.toString()
        val positions = linkedMapOf<String, Holding>()
        val ids = mutableSetOf<String>()
        var cash = 0L
        try {
            // The stored order breaks same-day ties, including on edits and backup/restore.
            for (event in snapshot.investments.sortedBy { it.date }) {
                if (cutoff != null && event.date > cutoff) break
                require(event.id.isNotBlank() && ids.add(event.id)) { "投資紀錄 ID 空白或重複" }
                checkFields(event, banks)
                val settlement = settlementMinor(event)
                when (event.kind) {
                    InvestmentKind.DEPOSIT, InvestmentKind.WITHDRAW -> cash = Math.subtractExact(cash, settlement)
                    else -> {
                        positions.getOrPut(event.symbol) { Holding(event.symbol, event.us != null) }.applyEvent(event, settlement)
                        if (event.bankAccountId == null) cash = Math.addExact(cash, settlement)
                    }
                }
                require(cash >= 0) { "${event.date} 券商現金不足，請先記錄入金或改選直接交割的銀行" }
            }
            for (close in snapshot.closeHistory.prices) {
                if (cutoff == null || close.date <= cutoff) positions[close.symbol]?.applyClose(close)
            }
            for (close in snapshot.closeHistory.usPrices) {
                if (cutoff == null || close.date <= cutoff) positions[close.symbol]?.applyUsClose(close)
            }
            return Portfolio(positions.values.map { it.result() }, cash)
        } catch (error: ArithmeticException) {
            throw IllegalArgumentException("投資股數或金額超出可儲存範圍", error)
        }
    }

    private fun checkFields(e: InvestmentEvent, banks: Set<String>) = with(e) {
        require(validDate(date)) { "投資日期必須是有效的 yyyy-MM-dd" }
        require(bankAccountId == null || bankAccountId in banks) { "投資交割需選擇銀行帳戶" }
        if (settlementDate != null) {
            require(bankAccountId != null && (kind == InvestmentKind.BUY || kind == InvestmentKind.SELL)) { "只有銀行直接交割的買賣可另訂交割日" }
            require(validDate(settlementDate) && settlementDate >= date) { "交割日必須是有效日期且不得早於成交日" }
        }
        require(!autoSettlement || settlementDate != null && settlementDate > date) { "自動交割日必須晚於成交日" }
        require(feeMinor >= 0 && taxMinor >= 0) { "投資手續費與稅不可為負" }
        require(!wholeDollarGross || kind == InvestmentKind.BUY || kind == InvestmentKind.SELL) { "整元成交價金僅適用於買賣" }
        val funding = kind == InvestmentKind.DEPOSIT || kind == InvestmentKind.WITHDRAW
        if (funding) {
            require(symbol.isEmpty() && name.isEmpty() && bankAccountId != null) { "入金與出金必須指定銀行帳戶" }
        } else {
            if (us == null) require(taiwanSymbol.matches(symbol)) { "請輸入有效台股或台灣 ETF 代號" }
            require(name == name.trim() && name.length <= 100) { "標的名稱最多 100 字，且前後不可留白" }
        }
        if (us != null) UsInvestments.validate(e, us)
        when (kind) {
            InvestmentKind.BUY, InvestmentKind.SELL ->
                require(shares > 0 && priceMinor > 0 && amountMinor == 0L) { "買賣需填入正整數股數及正成交價" }
            InvestmentKind.QUOTE ->
                require(priceMinor > 0 && shares == 0L && amountMinor == 0L && feeMinor == 0L && taxMinor == 0L && bankAccountId == null) { "估值紀錄只需填入單價" }
            else ->
                require(amountMinor > 0 && shares == 0L && priceMinor == 0L && feeMinor == 0L && taxMinor == 0L) { "現金股息、入金與出金請填寫實收付淨額" }
        }
    }

    internal fun validDate(value: String): Boolean = dateFormat.matches(value) &&
        runCatching { LocalDate.parse(value).year in 1..9999 }.getOrDefault(false)

    private class Holding(private val symbol: String, isUs: Boolean) {
        var name = symbol
        var shares = 0L
        private val trades = TradeAccumulator()
        val twdCosts = MovingAverageCosts()
        val usdCosts = if (isUs) MovingAverageCosts() else null
        var fxRate: String? = null
        var fxDay: String? = null
        var fxFromQuote = false
        var pending = 0
        var dividends = 0L
        var price: Long? = null
        var priceDate: String? = null
        var quoted = false
        var priceSource: String? = null

        fun applyEvent(e: InvestmentEvent, settlement: Long) {
            if (e.name.isNotEmpty()) name = e.name
            val isPending = e.awaitingTwdSettlement
            if (isPending) pending++
            when (e.kind) {
                InvestmentKind.BUY -> {
                    trades.buy(e, shares)
                    shares = Math.addExact(shares, e.shares)
                    twdCosts.buy(if (isPending) null else Math.negateExact(settlement))
                    usdCosts?.buy(Math.multiplyExact(e.shares, e.priceMinor))
                }
                InvestmentKind.SELL -> {
                    require(e.shares <= shares) { "${e.date} $symbol 可賣股數不足" }
                    trades.sell(e, shares)
                    twdCosts.sell(if (isPending) null else settlement, e.shares, shares)
                    usdCosts?.sell(Math.multiplyExact(e.shares, e.priceMinor), e.shares, shares)
                    shares -= e.shares
                }
                InvestmentKind.DIVIDEND -> dividends = Math.addExact(dividends, settlement)
                InvestmentKind.QUOTE -> Unit
                else -> error("資金轉入與轉出不可套用在持股")
            }
            if (e.priceMinor > 0 && (e.date != priceDate || !quoted || e.kind == InvestmentKind.QUOTE)) {
                price = e.priceMinor
                priceDate = e.date
                quoted = e.kind == InvestmentKind.QUOTE
                priceSource = if (quoted) "手動估值" else "成交價"
            }
            e.us?.usdTwdRate?.let { rate ->
                if (fxDay != e.date || !fxFromQuote || e.kind == InvestmentKind.QUOTE) {
                    fxRate = rate
                    fxDay = e.date
                    fxFromQuote = e.kind == InvestmentKind.QUOTE
                }
            }
        }

        fun applyClose(close: OfficialClose) {
            val lastDay = priceDate
            if (lastDay != null && (lastDay > close.date || (lastDay == close.date && quoted))) return
            price = close.priceMinor
            priceDate = close.date
            quoted = false
            priceSource = close.source.label
        }

        fun applyUsClose(close: UsClose) {
            // A newer price and a newer FX observation can come from different records.
            if (fxDay == null || fxDay!! < close.rateDate || (fxDay == close.rateDate && !fxFromQuote)) {
                fxRate = close.usdTwdRate
                fxDay = close.rateDate
                fxFromQuote = false
            }
            if (priceDate != null && (priceDate!! > close.date || (priceDate == close.date && quoted))) return
            price = close.priceUsdMinor
            priceDate = close.date
            priceSource = "Market History 收盤價"
            quoted = false
        }

        fun result(): InvestmentPosition {
            val nativeValue = if (shares == 0L) 0L else price?.let { Math.multiplyExact(shares, it) }
            val market = if (usdCosts == null || shares == 0L) nativeValue
                else fxRate?.let { UsInvestments.twdValue(requireNotNull(nativeValue), it) }
            val cost = twdCosts.remaining
            val realized = twdCosts.realized
            val unrealized = if (market != null && cost != null) Math.subtractExact(market, cost) else null
            val total = if (unrealized != null && realized != null)
                (realized.toBigInteger() + dividends.toBigInteger() + unrealized.toBigInteger()).toLongExactCompat() else null
            val us = usdCosts?.let { costs ->
                val priceGain = (requireNotNull(nativeValue).toBigInteger() - requireNotNull(costs.remaining).toBigInteger()
                    + requireNotNull(costs.realized).toBigInteger()).toLongExactCompat()
                UsPositionDetails(price, priceGain, fxRate, fxDay, pending)
            }
            return InvestmentPosition(symbol, name, shares, cost, realized, dividends, price.takeIf { us == null },
                priceDate, market, unrealized, total, priceSource, us, trades.summary(shares, cost, unrealized))
        }
    }

    private class MovingAverageCosts {
        var remaining: Long? = 0L
        var realized: Long? = 0L

        fun buy(amount: Long?) {
            remaining = amount?.let { purchase -> remaining?.let { Math.addExact(it, purchase) } }
        }

        fun sell(proceeds: Long?, sold: Long, held: Long) {
            val basis = remaining
            // Round only the allocated cost. Liquidation always leaves an exact zero, even with a pending buy.
            val allocated = if (sold == held) basis else basis?.toBigDecimal()?.multiply(sold.toBigDecimal())
                ?.divide(held.toBigDecimal(), 0, RoundingMode.HALF_UP)?.longValueExact()
            remaining = if (sold == held) 0L else if (basis != null && allocated != null) basis - allocated else null
            realized = if (proceeds != null && allocated != null)
                realized?.let { Math.addExact(it, Math.subtractExact(proceeds, allocated)) } else null
        }
    }
}
