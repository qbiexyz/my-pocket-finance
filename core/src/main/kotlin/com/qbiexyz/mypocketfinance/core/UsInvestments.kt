package com.qbiexyz.mypocketfinance.core

import kotlinx.serialization.Serializable
import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import java.math.RoundingMode

/** An actual settlement already includes the broker's fees and currency conversion. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable data class UsTradeDetails(
    val settledTwdMinor: Long? = null,
    val usdTwdRate: String? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val grossDividendUsdMinor: Long? = null,
    @EncodeDefault(EncodeDefault.Mode.NEVER) val withholdingUsdMinor: Long? = null
)

data class UsPositionDetails(
    val priceUsdMinor: Long?, val totalPriceGainUsdMinor: Long,
    val usdTwdRate: String?, val rateDate: String?, val pendingCount: Int
)

object UsInvestments {
    // Covers ordinary and class-share symbols, e.g. AAPL, VOO and BRK.B.
    private val symbolFormat = Regex("[A-Z][A-Z0-9]{0,9}(?:[.-][A-Z0-9]{1,5})?")
    fun validSymbol(symbol: String) = symbolFormat.matches(symbol)
    private val decimalRate = Regex("[0-9]+(?:\\.[0-9]+)?")

    fun validRate(value: String) = value.length in 1..32 && decimalRate.matches(value) &&
        value.toBigDecimal().signum() > 0

    fun checkDividendBreakdown(gross: Long?, withheld: Long?) {
        require(gross == null || gross > 0L) { "美元稅前股息須大於零" }
        require(withheld == null || withheld >= 0L) { "美元預扣稅不能為負" }
        require(gross == null || withheld == null || withheld <= gross) { "美元預扣稅不能超過稅前股息" }
    }

    internal fun validate(event: InvestmentEvent, details: UsTradeDetails) = with(event) {
        require(symbolFormat.matches(symbol)) { "請輸入有效美股代號，例如 AAPL 或 BRK.B" }
        require(!autoSettlement && !wholeDollarGross) { "美股交割請使用券商台幣實收付金額與日期" }
        require(feeMinor == 0L && taxMinor == 0L) { "美股實收付金額已包含費稅" }
        require(details.usdTwdRate == null || validRate(details.usdTwdRate)) { "估值匯率須為正數（每美元可換台幣）" }
        val gross = details.grossDividendUsdMinor
        val withheld = details.withholdingUsdMinor
        if (kind != InvestmentKind.DIVIDEND) require(gross == null && withheld == null) { "美元配息明細只適用於現金股息" }
        when (kind) {
            InvestmentKind.BUY, InvestmentKind.SELL -> {
                require(bankAccountId != null) { "請指定台幣交割帳戶" }
                details.settledTwdMinor?.let {
                    require(it > 0L && settlementDate != null) { "確認交割請填實際台幣金額及收付日期" }
                }
            }
            InvestmentKind.QUOTE ->
                require(details.usdTwdRate != null && details.settledTwdMinor == null) { "美股估值需填美元股價及匯率" }
            InvestmentKind.DIVIDEND -> {
                require(bankAccountId != null && details.settledTwdMinor == null && details.usdTwdRate == null) { "股息請填入帳帳戶與實收台幣" }
                checkDividendBreakdown(gross, withheld)
            }
            else -> throw IllegalArgumentException("美股紀錄支援買進、賣出、現金股息與估值")
        }
    }

    /** USD cents and TWD minor units use the same decimal scale. Round only the complete holding. */
    internal fun twdValue(usdMinor: Long, rate: String): Long =
        usdMinor.toBigDecimal().multiply(rate.toBigDecimal()).setScale(0, RoundingMode.HALF_UP).longValueExact()
}
