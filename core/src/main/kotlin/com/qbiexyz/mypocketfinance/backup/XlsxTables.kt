package com.qbiexyz.mypocketfinance.backup

import java.io.ByteArrayOutputStream
import java.io.OutputStreamWriter
import java.io.Writer
import java.math.BigDecimal
import java.time.LocalDate
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/** Excel percentages are numeric fractions. Keep them distinct from monetary values with the same scale. */
internal data class WorkbookRatio(val fraction: BigDecimal)

/** Whole-dollar display style, with the unrounded numeric amount saved in each cell. */
internal data class WorkbookTwd(val amount: BigDecimal)

/** Writes the small subset of SpreadsheetML used by the analysis workbook, directly into a ZIP stream. */
internal class XlsxTables private constructor(
    private val zip: ZipOutputStream, private val names: List<String>, private val activeTab: Int
) {
    private var sheetCount = 0

    companion object {
        private const val MAIN = "http://schemas.openxmlformats.org/spreadsheetml/2006/main"
        private const val REL = "http://schemas.openxmlformats.org/officeDocument/2006/relationships"
        private const val PACKAGE_REL = "http://schemas.openxmlformats.org/package/2006/relationships"
        private const val TYPE = "application/vnd.openxmlformats-officedocument.spreadsheetml"
        private const val STYLES = """<styleSheet xmlns="$MAIN"><numFmts count="2"><numFmt numFmtId="164" formatCode="yyyy-mm-dd"/><numFmt numFmtId="165" formatCode="#,##0.0000"/></numFmts>
<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><color rgb="FFFFFFFF"/><sz val="11"/><name val="Calibri"/></font></fonts>
<fills count="3"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill><fill><patternFill patternType="solid"><fgColor rgb="FF254D69"/><bgColor indexed="64"/></patternFill></fill></fills>
<borders count="1"><border/></borders><cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>
<cellXfs count="7"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/><xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/><xf numFmtId="4" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
<xf numFmtId="10" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/><xf numFmtId="165" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>
<xf numFmtId="3" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/></cellXfs>
<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>"""

        fun encode(names: List<String>, activeTab: Int = 0, tables: XlsxTables.() -> Unit): ByteArray {
            require(activeTab in names.indices)
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                XlsxTables(zip, names, activeTab).apply {
                    writePackage()
                    tables()
                    check(sheetCount == names.size)
                }
            }
            return bytes.toByteArray()
        }

        // One-based SpreadsheetML columns continue with AA after Z.
        private fun column(number: Int): String = buildString {
            var remaining = number
            while (remaining > 0) {
                remaining--
                append('A' + remaining % 26)
                remaining /= 26
            }
        }.reversed()
    }

    private fun entry(path: String, body: Writer.() -> Unit) {
        zip.putNextEntry(ZipEntry(path).apply { time = 315532800000L })
        OutputStreamWriter(zip, Charsets.UTF_8).buffered().apply {
            write("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
            body()
            flush()
        }
        zip.closeEntry()
    }

    private fun writePackage() {
        entry("[Content_Types].xml") {
            write("""<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="$TYPE.sheet.main+xml"/><Override PartName="/xl/styles.xml" ContentType="$TYPE.styles+xml"/>""")
            for (n in 1..names.size) write("""<Override PartName="/xl/worksheets/sheet$n.xml" ContentType="$TYPE.worksheet+xml"/>""")
            write("</Types>")
        }
        entry("_rels/.rels") {
            write("""<Relationships xmlns="$PACKAGE_REL"><Relationship Id="rId1" Type="$REL/officeDocument" Target="xl/workbook.xml"/></Relationships>""")
        }
        entry("xl/workbook.xml") {
            write("""<workbook xmlns="$MAIN" xmlns:r="$REL"><bookViews><workbookView activeTab="$activeTab"/></bookViews><sheets>""")
            names.forEachIndexed { index, name -> write("""<sheet name="$name" sheetId="${index + 1}" r:id="rId${index + 1}"/>""") }
            write("</sheets></workbook>")
        }
        entry("xl/_rels/workbook.xml.rels") {
            write("""<Relationships xmlns="$PACKAGE_REL">""")
            for (n in 1..names.size) write("""<Relationship Id="rId$n" Type="$REL/worksheet" Target="worksheets/sheet$n.xml"/>""")
            write("""<Relationship Id="styles" Type="$REL/styles" Target="styles.xml"/></Relationships>""")
        }
        entry("xl/styles.xml") { write(STYLES) }
    }

    fun sheet(headers: List<String>, frozenColumns: Int = 1, body: TableRows.() -> Unit) {
        require(headers.size in 2..16384 && frozenColumns in 1 until headers.size)
        sheetCount++
        entry("xl/worksheets/sheet$sheetCount.xml") {
            val topLeft = "${column(frozenColumns + 1)}2"
            val selected = if (sheetCount - 1 == activeTab) 1 else 0
            write("""<worksheet xmlns="$MAIN"><sheetViews><sheetView workbookViewId="0" tabSelected="$selected"><pane xSplit="$frozenColumns" ySplit="1" topLeftCell="$topLeft" activePane="bottomRight" state="frozen"/><selection pane="bottomRight" activeCell="$topLeft" sqref="$topLeft"/></sheetView></sheetViews><cols>""")
            headers.forEachIndexed { index, title ->
                val width = when {
                    title == "欄位與計算說明" -> 108
                    title in listOf("項目名稱", "拆分項目", "名稱", "狀態說明", "說明", "指標", "工作表或主題") -> 36
                    title.endsWith("識別碼") -> 31
                    title in listOf("帳戶名稱", "付款帳戶", "收款帳戶", "收付帳戶", "估值來源", "類型", "狀態") -> 25
                    else -> maxOf(16, title.length * 2 + 5)
                }
                write("""<col min="${index + 1}" max="${index + 1}" width="$width" customWidth="1"/>""")
            }
            write("</cols><sheetData>")
            val rows = TableRows(this, headers.size)
            rows.row(*headers.toTypedArray())
            rows.body()
            write("""</sheetData><autoFilter ref="A1:${rows.lastCell}"/></worksheet>""")
        }
    }

    internal class TableRows(private val xml: Writer, width: Int) {
        private val columns = List(width) { column(it + 1) }
        private var count = 0
        val lastCell: String get() = "${columns.last()}$count"

        fun row(vararg cells: Any?) {
            require(cells.size == columns.size) { "分析表欄位數不符，預期 ${columns.size}，收到 ${cells.size}" }
            count++
            val height = if (count == 1) """ ht="23" customHeight="1"""" else ""
            xml.write("""<row r="$count"$height>""")
            cells.forEachIndexed { index, value ->
                val ref = "${columns[index]}$count"
                when (value) {
                    null, "" -> Unit
                    is String -> text(ref, value)
                    is LocalDate -> {
                        // Excel's 1900 date system includes a fictitious leap day. Older dates remain exact ISO text.
                        if (value.year < 1900) text(ref, value.toString()) else {
                            val serial = value.toEpochDay() + if (value < LocalDate.of(1900, 3, 1)) 25568 else 25569
                            number(ref, serial.toString(), 3)
                        }
                    }
                    is Int, is Long, is BigDecimal, is WorkbookRatio, is WorkbookTwd -> {
                        val decimal = when (value) {
                            is WorkbookRatio -> value.fraction
                            is WorkbookTwd -> value.amount
                            is BigDecimal -> value
                            else -> BigDecimal(value.toString())
                        }
                        val style = when {
                            value is WorkbookRatio -> 4
                            value is WorkbookTwd -> 6
                            decimal.scale() == 4 -> 5
                            decimal.scale() == 2 -> 2
                            else -> 0
                        }
                        // Preserve unusually large values exactly when Excel's 15 significant digits are insufficient.
                        if (decimal.stripTrailingZeros().precision() > 15) text(ref, decimal.toPlainString())
                        else number(ref, decimal.toPlainString(), style)
                    }
                    else -> error("不支援的分析欄位")
                }
            }
            xml.write("</row>")
        }

        private fun number(ref: String, value: String, style: Int) =
            xml.write("""<c r="$ref" s="$style"><v>$value</v></c>""")

        private fun text(ref: String, value: String) {
            val style = if (count == 1) 1 else 0
            xml.write("""<c r="$ref" s="$style" t="inlineStr"><is><t xml:space="preserve">""")
            // Inline string cells are always literal, even for titles starting with "=".
            val limit = value.length.coerceAtMost(32767)
            var i = 0
            while (i < limit) {
                val c = value[i++]
                when (c) {
                    '<' -> xml.write("&lt;")
                    '>' -> xml.write("&gt;")
                    '&' -> xml.write("&amp;")
                    '\r' -> xml.write("&#13;")
                    '_' -> {
                        // Excel decodes literal _xHHHH_ sequences unless the underscore itself is escaped.
                        val escaped = i + 5 < limit && value[i].equals('x', true) && value[i + 5] == '_' &&
                            (i + 1..i + 4).all { value[it].digitToIntOrNull(16) != null }
                        xml.write(if (escaped) "_x005F_" else "_")
                    }
                    else -> when {
                        c.isHighSurrogate() && i < limit && value[i].isLowSurrogate() -> {
                            xml.write(value, i - 1, 2)
                            i++
                        }
                        c.isSurrogate() || c.code in 0xFFFE..0xFFFF || (c < ' ' && c != '\n' && c != '\t') -> xml.write(0xFFFD)
                        else -> xml.write(c.code)
                    }
                }
            }
            xml.write("</t></is></c>")
        }
    }
}
