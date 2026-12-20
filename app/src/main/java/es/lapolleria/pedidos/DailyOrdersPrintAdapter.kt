package es.lapolleria.pedidos

import android.content.Context
import android.graphics.Color
import android.graphics.Paint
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

internal class DailyOrdersPrintAdapter(
    private val context: Context,
    private val title: String,
    private val contents: String
) : PrintDocumentAdapter() {
    private lateinit var attributes: PrintAttributes
    private lateinit var layout: StaticLayout
    private val pageLines = mutableListOf<IntRange>()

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
                val width = pdf.pageContentRect.width()
                val height = pdf.pageContentRect.height()
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    color = Color.BLACK
                    textSize = 11f
                }
                layout = StaticLayout.Builder.obtain(contents, 0, contents.length, paint, width)
                    .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                    .setLineSpacing(3f, 1f)
                    .build()
                pageLines.clear()
                var first = 0
                while (first < layout.lineCount) {
                    val top = layout.getLineTop(first)
                    var end = first + 1
                    while (end < layout.lineCount && layout.getLineTop(end + 1) - top <= height) end++
                    pageLines.add(first until end)
                    first = end
                }
            }
            val info = PrintDocumentInfo.Builder("$title.pdf")
                .setContentType(PrintDocumentInfo.CONTENT_TYPE_DOCUMENT)
                .setPageCount(pageLines.size)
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
        val selected = pageLines.indices.filter { index -> pages.any { index in it.start..it.end } }
        try {
            ParcelFileDescriptor.AutoCloseOutputStream(destination).use { output ->
                withPdf { pdf ->
                    for (index in selected) {
                        if (cancellation.isCanceled) break
                        val lines = pageLines[index]
                        val page = pdf.startPage(index)
                        val bounds = pdf.pageContentRect
                        val canvas = page.canvas
                        val top = layout.getLineTop(lines.first)
                        val height = layout.getLineTop(lines.last + 1) - top
                        canvas.save()
                        canvas.clipRect(bounds.left, bounds.top, bounds.right, minOf(bounds.bottom, bounds.top + height))
                        canvas.translate(bounds.left.toFloat(), (bounds.top - top).toFloat())
                        layout.draw(canvas)
                        canvas.restore()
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
