package dev.moneylog.data

import dev.moneylog.core.Ledger
import dev.moneylog.core.Op
import dev.moneylog.core.Transfer
import dev.moneylog.core.Tx
import dev.moneylog.core.TxType
import dev.moneylog.core.accountName
import dev.moneylog.core.categoryName
import dev.moneylog.core.tr
import java.io.OutputStream
import java.time.LocalDateTime

/** Spreadsheet exports of the operations. */
object Export {
    private sealed interface Cell {
        data class Text(val value: String) : Cell
        data class Number(val minor: Long) : Cell
        data class Int(val value: kotlin.Int) : Cell
        data object Empty : Cell
    }

    private fun header(ledger: Ledger): List<String> = listOf(
        tr("Дата", "Date"),
        tr("Тип", "Type"),
        tr("Сумма", "Amount"),
        tr("Валюта", "Currency"),
        tr("Сумма в ", "Amount in ") + ledger.mainCurrency,
        tr("Счёт", "Account"),
        tr("Категория / на счёт", "Category / to account"),
        tr("Получено", "Received"),
        tr("Комментарий", "Comment"),
        tr("Теги", "Tags"),
        tr("Необходимость", "Necessity"),
    )

    private fun rows(ledger: Ledger): Sequence<List<Cell>> {
        val all: List<Op> = (ledger.txs + ledger.transfers)
            .sortedWith(compareByDescending<Op> { it.date }.thenByDescending { it.created })
        return all.asSequence().map { op ->
            when (op) {
                is Tx -> {
                    val currency = op.realCurrency ?: op.accountCurrency ?: ledger.mainCurrency
                    listOf(
                        Cell.Text(op.date.toString()),
                        Cell.Text(
                            when {
                                op.isAdjustment -> tr("корректировка", "adjustment")
                                op.type == TxType.INCOME -> tr("доход", "income")
                                else -> tr("расход", "expense")
                            },
                        ),
                        Cell.Number((if (op.type == TxType.INCOME) 1 else -1) * (op.realAmount ?: op.amountOnAccount)),
                        Cell.Text(currency),
                        Cell.Number((if (op.type == TxType.INCOME) 1 else -1) * op.amountMain),
                        Cell.Text(ledger.accountName(op.accountId)),
                        Cell.Text(ledger.categoryName(op.categoryId)),
                        Cell.Empty,
                        Cell.Text(op.comment),
                        Cell.Text(op.tagIds.mapNotNull { ledger.tagById[it]?.name }.joinToString(", ")),
                        ledger.effectiveNecessity(op)?.takeIf { op.type == TxType.EXPENSE }?.let { Cell.Int(it) } ?: Cell.Empty,
                    )
                }
                is Transfer -> listOf(
                    Cell.Text(op.date.toString()),
                    Cell.Text(tr("перевод", "transfer")),
                    Cell.Number(op.fromAmount),
                    Cell.Text(op.fromCurrency),
                    Cell.Empty,
                    Cell.Text(ledger.accountName(op.fromId)),
                    Cell.Text(ledger.accountName(op.toId)),
                    Cell.Number(op.received),
                    Cell.Text(op.comment),
                    Cell.Empty,
                    Cell.Empty,
                )
            }
        }
    }

    private fun decimal(minor: Long): String {
        val a = Math.abs(minor)
        return (if (minor < 0) "-" else "") + "${a / 100}.${(a % 100).toString().padStart(2, '0')}"
    }

    /** A spreadsheet would run a text starting with these as a formula. */
    private fun defuse(text: String): String =
        if (text.isNotEmpty() && text[0] in "=+-@\t\r") "'$text" else text

    private fun csvField(text: String): String =
        if (text.any { it == ';' || it == '"' || it == '\n' || it == '\r' }) "\"${text.replace("\"", "\"\"")}\"" else text

    /** UTF-8 with a byte order mark and ';' — opens correctly in Excel as is. */
    fun csv(ledger: Ledger, out: OutputStream) {
        val writer = out.bufferedWriter(Charsets.UTF_8)
        writer.write(0xFEFF) // byte order mark
        writer.write(header(ledger).joinToString(";") { csvField(it) })
        writer.write("\r\n")
        for (row in rows(ledger)) {
            writer.write(
                row.joinToString(";") { cell ->
                    when (cell) {
                        is Cell.Text -> csvField(defuse(cell.value))
                        is Cell.Number -> decimal(cell.minor)
                        is Cell.Int -> cell.value.toString()
                        Cell.Empty -> ""
                    }
                },
            )
            writer.write("\r\n")
        }
        writer.flush()
    }

    private fun xml(text: String): String {
        val out = StringBuilder(text.length)
        for (c in text) {
            when {
                c == '&' -> out.append("&amp;")
                c == '<' -> out.append("&lt;")
                c == '>' -> out.append("&gt;")
                c == '"' -> out.append("&quot;")
                // Control characters are not allowed in XML at all.
                c < ' ' && c != '\n' && c != '\t' -> Unit
                else -> out.append(c)
            }
        }
        return out.toString()
    }

    private fun column(i: kotlin.Int) = ('A' + i).toString()

    /** A minimal Excel workbook with one sheet. */
    fun xlsx(ledger: Ledger, out: OutputStream, time: LocalDateTime) {
        val sheet = StringBuilder()
        sheet.append("""<?xml version="1.0" encoding="UTF-8" standalone="yes"?>""")
        sheet.append("""<worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">""")
        sheet.append("""<sheetViews><sheetView workbookViewId="0"><pane ySplit="1" topLeftCell="A2" state="frozen"/></sheetView></sheetViews>""")
        sheet.append("<cols>")
        listOf(12, 14, 14, 8, 16, 22, 26, 14, 40, 20, 14).forEachIndexed { i, w ->
            sheet.append("""<col min="${i + 1}" max="${i + 1}" width="$w" customWidth="1"/>""")
        }
        sheet.append("</cols><sheetData>")
        fun row(number: kotlin.Int, cells: List<Cell>, style: kotlin.Int = 0) {
            sheet.append("<row r=\"$number\">")
            cells.forEachIndexed { i, cell ->
                val ref = column(i) + number
                when (cell) {
                    is Cell.Text -> sheet.append("<c r=\"$ref\" t=\"inlineStr\" s=\"$style\"><is><t xml:space=\"preserve\">")
                        .append(xml(cell.value)).append("</t></is></c>")
                    is Cell.Number -> sheet.append("<c r=\"$ref\" s=\"2\"><v>").append(decimal(cell.minor)).append("</v></c>")
                    is Cell.Int -> sheet.append("<c r=\"$ref\"><v>").append(cell.value).append("</v></c>")
                    Cell.Empty -> Unit
                }
            }
            sheet.append("</row>")
        }
        row(1, header(ledger).map { Cell.Text(it) }, style = 1)
        var n = 2
        for (r in rows(ledger)) row(n++, r)
        sheet.append("</sheetData><autoFilter ref=\"A1:K${n - 1}\"/></worksheet>")

        val zip = ZipWriter(out, time)
        fun add(name: String, text: String) = zip.add(name, text.toByteArray(Charsets.UTF_8))
        add(
            "[Content_Types].xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>""",
        )
        add(
            "_rels/.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>""",
        )
        add(
            "xl/workbook.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="MoneyLog" sheetId="1" r:id="rId1"/></sheets></workbook>""",
        )
        add(
            "xl/_rels/workbook.xml.rels",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>""",
        )
        add(
            "xl/styles.xml",
            """<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts><fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills><borders count="1"><border/></borders><cellStyleXfs count="1"><xf/></cellStyleXfs><cellXfs count="3"><xf/><xf fontId="1" applyFont="1"/><xf numFmtId="4" applyNumberFormat="1"/></cellXfs></styleSheet>""",
        )
        add("xl/worksheets/sheet1.xml", sheet.toString())
        zip.finish()
    }
}
