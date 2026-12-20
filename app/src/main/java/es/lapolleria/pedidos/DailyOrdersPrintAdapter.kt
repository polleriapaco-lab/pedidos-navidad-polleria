package es.lapolleria.pedidos

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Rect
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import android.print.PageRange
import android.print.PrintAttributes
import android.print.PrintDocumentAdapter
import android.print.PrintDocumentInfo
import android.print.pdf.PrintedPdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import org.json.JSONArray

internal class DailyOrdersPrintAdapter(
    private val context: Context,
    private val title: String,
    private val contents: String
) : PrintDocumentAdapter() {
    private lateinit var attributes: PrintAttributes
    private data class Block(
        val layout: StaticLayout,
        val firstLine: Int,
        val endLine: Int,
        val y: Int,
        val separator: Boolean
    )

    private lateinit var bounds: Rect
    private val reportPages = mutableListOf<MutableList<Block>>()

    private inline fun withPdf(block: (PrintedPdfDocument) -> Unit) {
        val pdf = PrintedPdfDocument(context, attributes)
        try {
            block(pdf)
        } finally {
            pdf.close()
        }
    }

    override fun onLayout(
        oldAttributes: PrintAttributes?,
        newAttributes: PrintAttributes,
        cancellation: CancellationSignal,
        callback: LayoutResultCallback,
        extras: Bundle?
    ) {
        if (cancellation.isCanceled) {
            callback.onLayoutCancelled()
            return
        }
        try {
            attributes = newAttributes
            withPdf { pdf ->
                bounds = Rect(pdf.pageContentRect).apply {
                    // Keep the content clear of the physical printer's edges even when it reports zero margins.
                    left = maxOf(left, 42)
                    top = maxOf(top, 42)
                    right = minOf(right, pdf.pageWidth - 42)
                    bottom = minOf(bottom, pdf.pageHeight - 42)
                }
                require(bounds.width() > 0 && bounds.height() > 32)
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    textSize = 11f
                }
                val blocks = JSONArray(contents)
                reportPages.clear()
                reportPages.add(mutableListOf())
                var y = 0
                for (index in 0 until blocks.length()) {
                    val text = blocks.getString(index)
                    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, bounds.width())
                        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                        .setLineSpacing(3f, 1f)
                        .build()
                    val separator = index in 1 until blocks.length() - 1
                    val gap = if (index == 0) 0 else 12
                    if (y > 0 && y + gap + layout.height > bounds.height()) {
                        reportPages.add(mutableListOf())
                        y = 0
                    }
                    var firstLine = 0
                    while (firstLine < layout.lineCount) {
                        val top = layout.getLineTop(firstLine)
                        val spacing = if (firstLine == 0) gap else 0
                        y += spacing
                        var endLine = firstLine + 1
                        while (endLine < layout.lineCount &&
                            y + layout.getLineTop(endLine + 1) - top <= bounds.height()
                        ) endLine++
                        reportPages.last().add(Block(layout, firstLine, endLine, y, separator && firstLine == 0))
                        y += layout.getLineTop(endLine) - top
                        firstLine = endLine
                        if (firstLine < layout.lineCount) {
                            reportPages.add(mutableListOf())
                            y = 0
                        }
                    }
                }
            }
            val info = PrintDocumentInfo.Builder("$title.pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(reportPages.size)
                .build()
            callback.onLayoutFinished(info, oldAttributes != newAttributes)
        } catch (_: Exception) {
            callback.onLayoutFailed("No se pudo preparar el informe de pedidos.")
        }
    }

    override fun onWrite(
        pages: Array<out PageRange>,
        destination: ParcelFileDescriptor,
        cancellation: CancellationSignal,
        callback: WriteResultCallback
    ) {
        val selected = reportPages.indices.filter { index -> pages.any { index in it.start..it.end } }
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(destination).use { output ->
                withPdf { pdf ->
                    for (index in selected) {
                        if (cancellation.isCanceled) break
                        val page = pdf.startPage(index)
                        val canvas = page.canvas
                        val rule = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                            color = Color.DKGRAY
                            strokeWidth = 0.7f
                        }
                        for (block in reportPages[index]) {
                            val y = bounds.top + block.y
                            if (block.separator) {
                                canvas.drawLine(bounds.left.toFloat(), y - 6f, bounds.right.toFloat(), y - 6f, rule)
                            }
                            val top = block.layout.getLineTop(block.firstLine)
                            val height = block.layout.getLineTop(block.endLine) - top
                            canvas.save()
                            canvas.clipRect(bounds.left, y, bounds.right, minOf(bounds.bottom, y + height))
                            canvas.translate(bounds.left.toFloat(), (y - top).toFloat())
                            block.layout.draw(canvas)
                            canvas.restore()
                        }
                        pdf.finishPage(page)
                    }
                    if (!cancellation.isCanceled) pdf.writeTo(output)
                }
            }
            if (cancellation.isCanceled) callback.onWriteCancelled()
            else callback.onWriteFinished(selected.map { PageRange(it, it) }.toTypedArray())
        } catch (_: Exception) {
            if (cancellation.isCanceled) callback.onWriteCancelled()
            else callback.onWriteFailed("No se pudo guardar el PDF de pedidos.")
        }
    }
}
