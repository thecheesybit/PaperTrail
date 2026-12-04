package com.resyst.qscan.data.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.util.Log
import androidx.exifinterface.media.ExifInterface
import com.resyst.qscan.domain.model.ProcessingMode
import com.resyst.qscan.domain.model.QuestionPage
import com.resyst.qscan.domain.model.QuestionType
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream

/**
 * Generates clean, searchable, AI-readable A4 PDF documents using PdfBox-Android
 * and bundled NotoSans Unicode fonts.
 */
class AiReadablePdfGenerator(private val context: Context) {

    /** Display label per page id ("Question 7"), set for the duration of one [generate] call. */
    @Volatile
    private var labels: Map<String, String> = emptyMap()

    private fun labelOf(page: QuestionPage): String = labels[page.id] ?: "Question ${page.questionNumber}"

    /**
     * Compiles [pages] sorted by question number into an A4 PDF at [outFile].
     */
    suspend fun generate(
        title: String,
        pages: List<QuestionPage>,
        outFile: File
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            outFile.parentFile?.mkdirs()
            val ordered = PdfQuestionOrder.order(pages)
            labels = ordered.associate { it.page.id to it.label }
            val sortedPages = ordered.map { it.page }

            PDDocument().use { doc ->
                doc.documentInformation.apply {
                    this.title = title
                    this.subject = "Compiled Question Paper Reference"
                    this.creator = "re/syst PaperTrail"
                    this.producer = "re/syst PaperTrail Document Engine"
                    this.keywords = AgentInstructions.asPlainText
                }

                val regularFont = context.assets.open("fonts/NotoSans-Regular.ttf").use {
                    PDType0Font.load(doc, it)
                }
                val boldFont = context.assets.open("fonts/NotoSans-Bold.ttf").use {
                    PDType0Font.load(doc, it)
                }

                val cursor = PdfPageCursor(doc, regularFont, boldFont)
                try {
                    for (page in sortedPages) {
                        val effectiveMode = page.userOverrideMode ?: page.mode
                        when (effectiveMode) {
                            ProcessingMode.TEXT_EXTRACTED,
                            ProcessingMode.HYBRID_DIAGRAM -> renderTextQuestion(cursor, page, effectiveMode)
                            else -> renderImageFallback(cursor, page)
                        }
                    }

                    renderAgentInstructions(cursor)
                    if (cursor.replacedGlyphCount > 0) {
                        Log.w(TAG, "Replaced ${cursor.replacedGlyphCount} unsupported glyph(s) with '?'")
                    }
                } finally {
                    cursor.close()
                }

                doc.save(outFile)
            }

            outFile
        }
    }

    private data class WrappedBlock(
        val font: PDFont,
        val x: Float,
        val lines: List<String>
    )

    private fun renderTextQuestion(
        cursor: PdfPageCursor,
        page: QuestionPage,
        effectiveMode: ProcessingMode
    ) {
        val prefix = cursor.sanitize(cursor.boldFont, formatQuestionPrefix(page))
        val prefixWidth = cursor.measureWidth(cursor.boldFont, prefix, BODY_FONT_SIZE) + PREFIX_BODY_GAP
        val bodyParagraphs = page.extractedQuestion
            .ifBlank { "(No extracted text)" }
            .split('\n')

        val firstParagraph = cursor.sanitize(cursor.regularFont, bodyParagraphs.firstOrNull().orEmpty())
        val firstLineMaxWidth = cursor.contentWidth - prefixWidth
        val inlineFirst = firstLineMaxWidth >= MIN_INLINE_BODY_WIDTH

        var firstSlice = ""
        val firstWrappedLines: List<String>
        if (inlineFirst) {
            val (slice, remainder) = cursor.splitFirstLine(
                font = cursor.regularFont,
                text = firstParagraph,
                maxWidth = firstLineMaxWidth,
                fontSize = BODY_FONT_SIZE
            )
            firstSlice = slice
            firstWrappedLines = if (remainder.isNotEmpty()) {
                cursor.wrapText(cursor.regularFont, BODY_FONT_SIZE, cursor.contentWidth, remainder)
            } else {
                emptyList()
            }
        } else {
            firstWrappedLines = if (firstParagraph.isNotEmpty()) {
                cursor.wrapText(cursor.regularFont, BODY_FONT_SIZE, cursor.contentWidth, firstParagraph)
            } else {
                emptyList()
            }
        }

        val extraParagraphLines = (1 until bodyParagraphs.size).map { idx ->
            val line = cursor.sanitize(cursor.regularFont, bodyParagraphs[idx])
            if (line.isNotEmpty()) {
                cursor.wrapText(cursor.regularFont, BODY_FONT_SIZE, cursor.contentWidth, line)
            } else {
                emptyList()
            }
        }

        val stemLineCount = 1 + firstWrappedLines.size + extraParagraphLines.sumOf { it.size.coerceAtLeast(1) }
        val stemHeight = stemLineCount * LINE_HEIGHT

        val diagImage = if (effectiveMode == ProcessingMode.HYBRID_DIAGRAM && !page.diagramCropPath.isNullOrBlank()) {
            val diagFile = File(page.diagramCropPath)
            if (diagFile.exists()) {
                loadJpegFromStream(cursor.doc, diagFile)
            } else {
                Log.w(TAG, "Diagram crop missing for Q${page.questionNumber}: ${diagFile.path}")
                null
            }
        } else {
            null
        }
        val diagDims = diagImage?.let { img ->
            val scale = minOf(
                DIAGRAM_MAX_WIDTH / img.width.toFloat(),
                DIAGRAM_MAX_HEIGHT / img.height.toFloat(),
                DIAGRAM_MAX_UPSCALE
            )
            (img.width * scale) to (img.height * scale)
        }
        val diagramHeight = diagDims?.let { DIAGRAM_TOP_GAP + it.second + DIAGRAM_BOTTOM_GAP } ?: 0f

        val optionBlocks = buildOptionBlocks(cursor, page)
        val optionsHeight = optionBlocks.sumOf { it.lines.size } * LINE_HEIGHT

        val directionLines = prepareDirectionLines(cursor, page.questionType)
        val directionHeight = DIRECTION_TOP_GAP + directionLines.size * DIRECTION_LINE_HEIGHT

        val totalBlockHeight = stemHeight + diagramHeight + optionsHeight + directionHeight + QUESTION_SPACING
        cursor.ensureBlockFits(totalBlockHeight)

        // Auto-corrected words used to be highlighted; teachers read the yellow as "marked answer",
        // so the PDF now shows plain text only (corrections are still recorded on the page).
        val highlightedWords: Set<String> = emptySet()

        // Draw stem
        if (inlineFirst) {
            cursor.drawTextAt(cursor.boldFont, BODY_FONT_SIZE, MARGIN, prefix)
            if (firstSlice.isNotEmpty()) {
                cursor.drawTextWithHighlights(cursor.regularFont, BODY_FONT_SIZE, MARGIN + prefixWidth, firstSlice, highlightedWords)
            }
            cursor.advanceLine()
        } else {
            cursor.drawTextAt(cursor.boldFont, BODY_FONT_SIZE, MARGIN, prefix)
            cursor.advanceLine()
        }
        cursor.drawWrappedLines(cursor.regularFont, BODY_FONT_SIZE, MARGIN, firstWrappedLines, highlightedWords)

        for (lines in extraParagraphLines) {
            if (lines.isNotEmpty()) {
                cursor.drawWrappedLines(cursor.regularFont, BODY_FONT_SIZE, MARGIN, lines, highlightedWords)
            } else {
                cursor.advanceLine()
            }
        }

        // Draw optional diagram
        if (diagImage != null && diagDims != null) {
            val (drawW, drawH) = diagDims
            cursor.advanceY(DIAGRAM_TOP_GAP)
            cursor.ensurePage(minRemainingHeight = drawH + DIAGRAM_BOTTOM_GAP)
            cursor.drawImage(diagImage, MARGIN, drawW, drawH)
            cursor.advanceY(drawH + DIAGRAM_BOTTOM_GAP)
        }

        // Draw options + explicit AI/user direction line
        drawWrappedBlocks(cursor, optionBlocks, highlightedWords)
        drawDirectionLines(cursor, directionLines)

        cursor.advanceY(QUESTION_SPACING)
    }

    private fun formatQuestionPrefix(page: QuestionPage): String {
        val tag = when (page.questionType) {
            QuestionType.MULTI_SELECT -> " [Multi-Select]"
            QuestionType.TRUE_FALSE -> " [True/False]"
            QuestionType.SHORT_ANSWER -> " [Short Answer]"
            QuestionType.MATCHING_DROPDOWN -> " [Matching]"
            QuestionType.SINGLE_CHOICE -> " [Single Choice]"
            QuestionType.ESSAY_OR_CLOZE -> " [Essay/Cloze]"
            QuestionType.UNKNOWN -> ""
        }
        return "${labelOf(page)}$tag${PdfQuestionOrder.marksSuffix(page)}:"
    }

    /**
     * Appends the baked-in [AgentInstructions] on a page of its own at the end of the document,
     * so an AI agent handed only the PDF knows how to build the answer key.
     */
    private fun renderAgentInstructions(cursor: PdfPageCursor) {
        cursor.startNewPage()
        val width = cursor.contentWidth
        cursor.drawTextAt(cursor.boldFont, AGENT_TITLE_FONT_SIZE, MARGIN, AgentInstructions.TITLE)
        cursor.advanceY(AGENT_TITLE_FONT_SIZE + AGENT_PARAGRAPH_GAP)
        for (paragraph in AgentInstructions.paragraphs) {
            val isBullet = paragraph.startsWith(AgentInstructions.BULLET)
            val x = if (isBullet) MARGIN + OPTION_INDENT else MARGIN
            val text = cursor.sanitize(cursor.regularFont, paragraph)
            val lines = cursor.wrapText(cursor.regularFont, BODY_FONT_SIZE, width - (x - MARGIN), text)
            cursor.drawWrappedLines(cursor.regularFont, BODY_FONT_SIZE, x, lines)
            if (!isBullet) cursor.advanceY(AGENT_PARAGRAPH_GAP)
        }
    }

    private fun buildOptionBlocks(cursor: PdfPageCursor, page: QuestionPage): List<WrappedBlock> {
        val optionX = MARGIN + OPTION_INDENT
        val optionWidth = cursor.contentWidth - OPTION_INDENT
        val blocks = mutableListOf<WrappedBlock>()

        fun addBlock(font: PDFont, x: Float, maxWidth: Float, rawText: String) {
            val clean = cursor.sanitize(font, rawText)
            if (clean.isNotEmpty()) {
                val lines = cursor.wrapText(font, BODY_FONT_SIZE, maxWidth, clean)
                if (lines.isNotEmpty()) {
                    blocks.add(WrappedBlock(font, x, lines))
                }
            }
        }

        when (page.questionType) {
            QuestionType.MULTI_SELECT -> {
                for (option in page.extractedOptions) {
                    val shown = PdfQuestionOrder.displayOption(option.trimStart().removePrefix("[ ]").trim(), page.questionType)
                    addBlock(cursor.regularFont, optionX, optionWidth, "[ ] $shown")
                }
            }
            QuestionType.SHORT_ANSWER -> {
                addBlock(cursor.regularFont, optionX, optionWidth, "Answer: ____________________")
            }
            QuestionType.MATCHING_DROPDOWN -> {
                if (page.extractedOptions.isNotEmpty()) {
                    addBlock(cursor.boldFont, optionX, optionWidth, "Items to match:")
                    for (item in page.extractedOptions) {
                        addBlock(cursor.regularFont, optionX + OPTION_INDENT, optionWidth - OPTION_INDENT, item)
                    }
                }
                blocks.addAll(buildDropdownBlocks(cursor, page.dropdownOptions, optionX, optionWidth))
            }
            QuestionType.TRUE_FALSE,
            QuestionType.SINGLE_CHOICE,
            QuestionType.ESSAY_OR_CLOZE,
            QuestionType.UNKNOWN -> {
                for (option in page.extractedOptions) {
                    addBlock(cursor.regularFont, optionX, optionWidth, PdfQuestionOrder.displayOption(option, page.questionType))
                }
            }
        }
        return blocks
    }

    private fun buildDropdownBlocks(
        cursor: PdfPageCursor,
        dropdownOptions: List<String>,
        baseX: Float,
        maxWidth: Float
    ): List<WrappedBlock> {
        if (dropdownOptions.isEmpty()) return emptyList()
        val blocks = mutableListOf<WrappedBlock>()
        val heading = cursor.sanitize(cursor.boldFont, "Dropdown choices:")
        if (heading.isNotEmpty()) {
            blocks.add(
                WrappedBlock(
                    font = cursor.boldFont,
                    x = baseX,
                    lines = cursor.wrapText(cursor.boldFont, BODY_FONT_SIZE, maxWidth, heading)
                )
            )
        }
        for (choice in dropdownOptions) {
            val cleanChoice = cursor.sanitize(cursor.regularFont, "- $choice")
            if (cleanChoice.isNotEmpty()) {
                val lines = cursor.wrapText(cursor.regularFont, BODY_FONT_SIZE, maxWidth - OPTION_INDENT, cleanChoice)
                if (lines.isNotEmpty()) {
                    blocks.add(WrappedBlock(cursor.regularFont, baseX + OPTION_INDENT, lines))
                }
            }
        }
        return blocks
    }

    private fun drawWrappedBlocks(
        cursor: PdfPageCursor,
        blocks: List<WrappedBlock>,
        highlightedWords: Set<String> = emptySet()
    ) {
        for (block in blocks) {
            cursor.drawWrappedLines(block.font, BODY_FONT_SIZE, block.x, block.lines, highlightedWords)
        }
    }

    private fun prepareDirectionLines(cursor: PdfPageCursor, questionType: QuestionType): List<String> {
        // The per-question "Direction:" footers are no longer printed: the layout now mirrors Moodle's
        // review PDF, and the closing "Instructions for AI agents" page explains each question type.
        if (!PRINT_DIRECTION_LINES) return emptyList()
        val rawDirection = when (questionType) {
            QuestionType.SINGLE_CHOICE ->
                "Direction: Single-choice question — select the single most suitable option."
            QuestionType.MULTI_SELECT ->
                "Direction: Multi-select question — one or more options may apply; select all suitable options."
            QuestionType.TRUE_FALSE ->
                "Direction: True/False question — select either True or False."
            QuestionType.SHORT_ANSWER ->
                "Direction: Short-answer question — provide the exact value or concise answer."
            QuestionType.MATCHING_DROPDOWN ->
                "Direction: Matching question — match each numbered item with the most suitable dropdown choice."
            QuestionType.ESSAY_OR_CLOZE,
            QuestionType.UNKNOWN ->
                "Direction: Provide the most suitable answer based on the question above."
        }
        val clean = cursor.sanitize(cursor.regularFont, rawDirection)
        return cursor.wrapText(cursor.regularFont, DIRECTION_FONT_SIZE, cursor.contentWidth, clean)
    }

    private fun drawDirectionLines(cursor: PdfPageCursor, directionLines: List<String>) {
        if (directionLines.isEmpty()) return
        cursor.advanceY(DIRECTION_TOP_GAP)
        for (line in directionLines) {
            cursor.ensurePage(DIRECTION_LINE_HEIGHT)
            cursor.drawTextAt(
                font = cursor.regularFont,
                fontSize = DIRECTION_FONT_SIZE,
                x = MARGIN,
                text = line,
                r = DIRECTION_COLOR_R,
                g = DIRECTION_COLOR_G,
                b = DIRECTION_COLOR_B
            )
            cursor.advanceY(DIRECTION_LINE_HEIGHT)
        }
    }

    private fun renderImageFallback(cursor: PdfPageCursor, page: QuestionPage) {
        val headerText = when (page.questionType) {
            QuestionType.MATCHING_DROPDOWN -> "${labelOf(page)} [Matching]"
            QuestionType.MULTI_SELECT -> "${labelOf(page)} [Multi-Select]"
            QuestionType.TRUE_FALSE -> "${labelOf(page)} [True/False]"
            QuestionType.SHORT_ANSWER -> "${labelOf(page)} [Short Answer]"
            else -> labelOf(page)
        } + PdfQuestionOrder.marksSuffix(page)
        val header = cursor.sanitize(cursor.boldFont, headerText)
        val dropdownBlocks = buildDropdownBlocks(cursor, page.dropdownOptions, MARGIN, cursor.contentWidth)
        val dropdownHeight = if (dropdownBlocks.isNotEmpty()) {
            dropdownBlocks.sumOf { it.lines.size } * LINE_HEIGHT + 6f
        } else {
            0f
        }
        val directionLines = prepareDirectionLines(cursor, page.questionType)
        val directionHeight = DIRECTION_TOP_GAP + directionLines.size * DIRECTION_LINE_HEIGHT

        val image = loadFallbackImage(cursor.doc, page)
        if (image == null && page.extractedQuestion.isNotBlank()) {
            // No usable image but we have OCR text: emit the text, then flag the missing image.
            renderTextQuestion(cursor, page, ProcessingMode.TEXT_EXTRACTED)
            drawImageUnavailableNote(cursor, page)
            return
        }

        val noteHeight = if (image == null) LINE_HEIGHT else 0f
        val imageBottomGap = if (image != null) 14f else 0f
        val nonImageOverhead = FALLBACK_HEADER_HEIGHT + dropdownHeight + imageBottomGap + noteHeight +
            directionHeight + QUESTION_SPACING
        val desiredImageHeight = image?.let {
            minOf(FALLBACK_IMAGE_MAX_HEIGHT, cursor.contentWidth * it.height / it.width.toFloat())
        } ?: 0f
        val minImageHeight = if (image != null) MIN_FALLBACK_IMAGE_HEIGHT else 0f
        val neededHeight = nonImageOverhead + maxOf(minImageHeight, desiredImageHeight * 0.75f)

        if (!cursor.hasPage) {
            cursor.startNewPage()
        } else if (cursor.hasContentOnPage &&
            (cursor.remainingHeight < MIN_FALLBACK_PACK_HEIGHT || cursor.remainingHeight < neededHeight)
        ) {
            cursor.startNewPage()
        }

        val availH = (cursor.remainingHeight - nonImageOverhead).coerceAtLeast(64f)
        val maxH = minOf(FALLBACK_IMAGE_MAX_HEIGHT, availH)

        cursor.drawTextAt(cursor.boldFont, FALLBACK_HEADER_FONT_SIZE, MARGIN, header)
        cursor.advanceY(FALLBACK_HEADER_HEIGHT)

        if (dropdownBlocks.isNotEmpty()) {
            drawWrappedBlocks(cursor, dropdownBlocks)
            cursor.advanceY(6f)
        }

        if (image != null) {
            val scale = minOf(cursor.contentWidth / image.width.toFloat(), maxH / image.height.toFloat())
            val drawW = image.width * scale
            val drawH = image.height * scale
            cursor.drawImage(image, MARGIN, drawW, drawH)
            cursor.advanceY(drawH + imageBottomGap)
        } else {
            drawImageUnavailableNote(cursor, page)
        }

        drawDirectionLines(cursor, directionLines)
        cursor.advanceY(QUESTION_SPACING)
    }

    private fun drawImageUnavailableNote(cursor: PdfPageCursor, page: QuestionPage) {
        Log.w(TAG, "No readable image for Q${page.questionNumber}; emitting note")
        cursor.ensurePage(LINE_HEIGHT)
        cursor.drawTextAt(cursor.regularFont, BODY_FONT_SIZE, MARGIN, IMAGE_UNAVAILABLE_NOTE)
        cursor.advanceLine()
    }

    /** Prefers the enhanced image; falls back to the raw capture decoded with its EXIF orientation. */
    private fun loadFallbackImage(doc: PDDocument, page: QuestionPage): PDImageXObject? {
        val enhanced = page.enhancedImagePath?.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
        if (enhanced != null) {
            loadJpegFromStream(doc, enhanced)?.let { return it }
        }
        val raw = page.rawImagePath.takeIf { it.isNotBlank() }?.let(::File)?.takeIf { it.exists() }
        if (raw != null) {
            loadOrientedJpeg(doc, raw)?.let { return it }
        }
        return null
    }

    private fun loadJpegFromStream(doc: PDDocument, file: File): PDImageXObject? = try {
        FileInputStream(file).use { stream -> JPEGFactory.createFromStream(doc, stream) }
    } catch (t: Exception) {
        Log.e(TAG, "Failed to load image ${file.path}", t)
        null
    }

    private fun loadOrientedJpeg(doc: PDDocument, file: File): PDImageXObject? {
        var bitmap: Bitmap? = null
        return try {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.absolutePath, bounds)
            var sample = 1
            while (maxOf(bounds.outWidth, bounds.outHeight) / sample > RAW_DECODE_MAX_EDGE) sample *= 2
            val decoded = BitmapFactory.decodeFile(
                file.absolutePath,
                BitmapFactory.Options().apply { inSampleSize = sample }
            )
            if (decoded == null) {
                Log.e(TAG, "Could not decode raw image ${file.path}")
                null
            } else {
                val orientation = try {
                    ExifInterface(file.absolutePath).getAttributeInt(
                        ExifInterface.TAG_ORIENTATION,
                        ExifInterface.ORIENTATION_NORMAL
                    )
                } catch (e: Exception) {
                    Log.w(TAG, "EXIF read failed for ${file.name}", e)
                    ExifInterface.ORIENTATION_NORMAL
                }
                val matrix = exifMatrix(orientation)
                bitmap = if (matrix.isIdentity) {
                    decoded
                } else {
                    val rotated = Bitmap.createBitmap(decoded, 0, 0, decoded.width, decoded.height, matrix, true)
                    if (rotated !== decoded) decoded.recycle()
                    rotated
                }
                JPEGFactory.createFromImage(doc, bitmap, RAW_JPEG_QUALITY)
            }
        } catch (t: Exception) {
            Log.e(TAG, "Failed to load raw image ${file.path}", t)
            null
        } finally {
            bitmap?.takeIf { !it.isRecycled }?.recycle()
        }
    }

    private fun exifMatrix(orientation: Int): Matrix = Matrix().apply {
        when (orientation) {
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> postScale(-1f, 1f)
            ExifInterface.ORIENTATION_ROTATE_180 -> postRotate(180f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> { postRotate(90f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_90 -> postRotate(90f)
            ExifInterface.ORIENTATION_TRANSVERSE -> { postRotate(270f); postScale(-1f, 1f) }
            ExifInterface.ORIENTATION_ROTATE_270 -> postRotate(270f)
            else -> Unit
        }
    }

    private class PdfPageCursor(
        val doc: PDDocument,
        val regularFont: PDFont,
        val boldFont: PDFont
    ) {
        private val pageSize = PDRectangle.A4
        val contentWidth: Float = pageSize.width - MARGIN * 2f
        private val startY: Float = pageSize.height - MARGIN

        var cursorY: Float = startY
            private set
        var hasContentOnPage: Boolean = false
            private set

        private var stream: PDPageContentStream? = null
        private val glyphSupportCache = HashMap<Pair<PDFont, Char>, Boolean>()

        /** Number of characters replaced with '?' because no font glyph or fallback existed. */
        var replacedGlyphCount: Int = 0
            private set

        val hasPage: Boolean
            get() = stream != null

        val remainingHeight: Float
            get() = (cursorY - BOTTOM_MARGIN).coerceAtLeast(0f)

        fun startNewPage() {
            closeCurrentPage()
            val page = PDPage(pageSize)
            doc.addPage(page)
            stream = PDPageContentStream(doc, page)
            cursorY = startY
            hasContentOnPage = false
        }

        fun ensurePage(minRemainingHeight: Float = LINE_HEIGHT) {
            if (stream == null || cursorY - minRemainingHeight < BOTTOM_MARGIN) {
                startNewPage()
            }
        }

        fun ensureBlockFits(blockHeight: Float) {
            if (stream == null) {
                startNewPage()
            } else if (hasContentOnPage && remainingHeight < blockHeight) {
                startNewPage()
            }
        }

        fun closeCurrentPage() {
            stream?.close()
            stream = null
            hasContentOnPage = false
        }

        fun close() {
            closeCurrentPage()
        }

        fun advanceLine() {
            cursorY -= LINE_HEIGHT
        }

        fun advanceY(delta: Float) {
            cursorY -= delta
        }

        fun drawTextAt(
            font: PDFont,
            fontSize: Float,
            x: Float,
            text: String,
            r: Float = 0f,
            g: Float = 0f,
            b: Float = 0f
        ) {
            if (text.isEmpty()) return
            val cs = stream ?: run {
                startNewPage()
                stream!!
            }
            cs.setNonStrokingColor(r, g, b)
            cs.beginText()
            cs.setFont(font, fontSize)
            cs.newLineAtOffset(x, cursorY)
            cs.showText(text)
            cs.endText()
            hasContentOnPage = true
        }

        fun drawImage(image: com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject, x: Float, width: Float, height: Float) {
            val cs = stream ?: run {
                startNewPage()
                stream!!
            }
            cs.drawImage(image, x, cursorY - height, width, height)
            hasContentOnPage = true
        }

        fun drawTextWithHighlights(
            font: PDFont,
            fontSize: Float,
            x: Float,
            text: String,
            highlightedWords: Set<String>
        ) {
            if (text.isEmpty()) return
            if (highlightedWords.isNotEmpty()) {
                val spans = findHighlightWordSpans(text, highlightedWords)
                if (spans.isNotEmpty()) {
                    val cs = stream ?: run {
                        startNewPage()
                        stream!!
                    }
                    cs.setNonStrokingColor(HIGHLIGHT_R, HIGHLIGHT_G, HIGHLIGHT_B)
                    for (span in spans) {
                        val beforeW = measureWidth(font, text.substring(0, span.first), fontSize)
                        val wordW = measureWidth(font, text.substring(span.first, span.last + 1), fontSize)
                        cs.addRect(
                            x + beforeW - HIGHLIGHT_PAD_X,
                            cursorY - HIGHLIGHT_DESCENT,
                            wordW + HIGHLIGHT_PAD_X * 2f,
                            fontSize + HIGHLIGHT_PAD_Y
                        )
                    }
                    cs.fill()
                }
            }
            drawTextAt(font, fontSize, x, text)
        }

        fun drawWrappedLines(
            font: PDFont,
            fontSize: Float,
            x: Float,
            lines: List<String>,
            highlightedWords: Set<String> = emptySet()
        ) {
            for (line in lines) {
                ensurePage(LINE_HEIGHT)
                drawTextWithHighlights(font, fontSize, x, line, highlightedWords)
                advanceLine()
            }
        }

        fun splitFirstLine(
            font: PDFont,
            text: String,
            maxWidth: Float,
            fontSize: Float
        ): Pair<String, String> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return "" to ""
            if (measureWidth(font, trimmed, fontSize) <= maxWidth) return trimmed to ""

            val words = trimmed.split(Regex("\\s+"))
            val current = StringBuilder()
            var consumedWords = 0
            for (word in words) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (measureWidth(font, candidate, fontSize) <= maxWidth) {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word)
                    consumedWords++
                } else {
                    break
                }
            }

            if (consumedWords == 0) {
                return "" to trimmed
            }
            val remainder = words.drop(consumedWords).joinToString(" ")
            return current.toString() to remainder
        }

        fun wrapText(
            font: PDFont,
            fontSize: Float,
            maxWidth: Float,
            text: String
        ): List<String> {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return emptyList()

            val words = trimmed.split(Regex("\\s+"))
            val lines = mutableListOf<String>()
            val current = StringBuilder()

            for (word in words) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                if (measureWidth(font, candidate, fontSize) <= maxWidth) {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word)
                } else {
                    if (current.isNotEmpty()) {
                        lines.add(current.toString())
                        current.setLength(0)
                    }
                    if (measureWidth(font, word, fontSize) <= maxWidth) {
                        current.append(word)
                    } else {
                        val broken = breakLongWord(font, fontSize, maxWidth, word)
                        if (broken.isNotEmpty()) {
                            lines.addAll(broken.dropLast(1))
                            current.append(broken.last())
                        }
                    }
                }
            }
            if (current.isNotEmpty()) {
                lines.add(current.toString())
            }
            return lines
        }

        private fun breakLongWord(
            font: PDFont,
            fontSize: Float,
            maxWidth: Float,
            word: String
        ): List<String> {
            val parts = mutableListOf<String>()
            val chunk = StringBuilder()
            for (ch in word) {
                val candidate = "$chunk$ch"
                if (chunk.isNotEmpty() && measureWidth(font, candidate, fontSize) > maxWidth) {
                    parts.add(chunk.toString())
                    chunk.setLength(0)
                }
                chunk.append(ch)
            }
            if (chunk.isNotEmpty()) parts.add(chunk.toString())
            return parts
        }

        fun measureWidth(font: PDFont, text: String, fontSize: Float): Float {
            if (text.isEmpty()) return 0f
            return font.getStringWidth(text) / 1000f * fontSize
        }

        fun sanitize(font: PDFont, raw: String): String {
            if (raw.isEmpty()) return ""
            val sb = StringBuilder(raw.length)
            for (ch in raw) {
                when {
                    ch == '\t' || ch == '\r' || ch == '\n' -> sb.append(' ')
                    ch.code < 0x20 -> continue
                    ch.code in 0x20..0x7E -> sb.append(ch)
                    isCharSupported(font, ch) -> sb.append(ch)
                    else -> {
                        val mapped = MATH_GLYPH_FALLBACKS[ch]
                        if (mapped != null) {
                            sb.append(mapped)
                        } else {
                            sb.append('?')
                            replacedGlyphCount++
                        }
                    }
                }
            }
            return sb.toString().replace(Regex(" {2,}"), " ").trim()
        }

        private fun isCharSupported(font: PDFont, ch: Char): Boolean {
            val key = font to ch
            return glyphSupportCache.getOrPut(key) {
                runCatching { font.getStringWidth(ch.toString()) }.isSuccess
            }
        }
    }

    companion object {
        private const val PRINT_DIRECTION_LINES = false
        private const val MARGIN = 48f
        private const val BOTTOM_MARGIN = 60f
        private const val BODY_FONT_SIZE = 12f
        private const val FALLBACK_HEADER_FONT_SIZE = 11f
        private const val FALLBACK_HEADER_HEIGHT = 26f
        private const val DIRECTION_FONT_SIZE = 10.5f
        private const val DIRECTION_LINE_HEIGHT = 14f
        private const val DIRECTION_TOP_GAP = 6f
        private const val DIRECTION_COLOR_R = 0.30f
        private const val DIRECTION_COLOR_G = 0.35f
        private const val DIRECTION_COLOR_B = 0.40f
        private const val LINE_HEIGHT = 17f
        private const val AGENT_TITLE_FONT_SIZE = 15f
        private const val AGENT_PARAGRAPH_GAP = 8f
        private const val OPTION_INDENT = 12f
        private const val PREFIX_BODY_GAP = 5f
        private const val MIN_INLINE_BODY_WIDTH = 80f
        private const val DIAGRAM_MAX_WIDTH = 440f
        private const val DIAGRAM_MAX_HEIGHT = 240f
        private const val DIAGRAM_TOP_GAP = 12f
        private const val DIAGRAM_BOTTOM_GAP = 16f
        private const val TAG = "QScanPdf"
        private const val IMAGE_UNAVAILABLE_NOTE = "[image unavailable]"
        private const val DIAGRAM_MAX_UPSCALE = 1.5f
        private const val RAW_DECODE_MAX_EDGE = 2000
        private const val RAW_JPEG_QUALITY = 0.85f
        // Fit width, but allow up to ~70% of the A4 content height so full-screen captures stay readable.
        private val FALLBACK_IMAGE_MAX_HEIGHT = (PDRectangle.A4.height - MARGIN - BOTTOM_MARGIN) * 0.7f
        private const val MIN_FALLBACK_PACK_HEIGHT = 280f
        private const val MIN_FALLBACK_IMAGE_HEIGHT = 120f
        private const val QUESTION_SPACING = 22f
        private const val HIGHLIGHT_R = 1.0f
        private const val HIGHLIGHT_G = 0.94f
        private const val HIGHLIGHT_B = 0.45f
        private const val HIGHLIGHT_PAD_X = 1.5f
        private const val HIGHLIGHT_DESCENT = 2.5f
        private const val HIGHLIGHT_PAD_Y = 1.0f
        private val WORD_SPAN_REGEX = Regex("""\S+""")

        /** Returns character ranges within [line] whose alphanumeric word core is in [correctedWordsLower]. */
        internal fun findHighlightWordSpans(line: String, correctedWordsLower: Set<String>): List<IntRange> {
            if (line.isEmpty() || correctedWordsLower.isEmpty()) return emptyList()
            val spans = mutableListOf<IntRange>()
            for (m in WORD_SPAN_REGEX.findAll(line)) {
                val tok = m.value
                var s = 0
                var e = tok.length
                while (s < e && !tok[s].isLetterOrDigit()) s++
                while (e > s && !tok[e - 1].isLetterOrDigit()) e--
                if (e > s) {
                    val core = tok.substring(s, e).lowercase()
                    if (core in correctedWordsLower) {
                        spans.add((m.range.first + s)..(m.range.first + e - 1))
                    }
                }
            }
            return spans
        }

        private val MATH_GLYPH_FALLBACKS: Map<Char, String> = mapOf(
            '∑' to "Σ",
            '∏' to "Π",
            '−' to "-",
            '√' to "sqrt",
            '∇' to "grad ",
            '∂' to "d",
            '∫' to "int ",
            '≤' to "<=",
            '≥' to ">=",
            '≠' to "!=",
            '≈' to "~=",
            '∞' to "inf",
            '→' to "->",
            '∈' to " in ",
            '∉' to " not in ",
            '∪' to " U ",
            '∩' to " intersect ",
            '₀' to "_0", '₁' to "_1", '₂' to "_2", '₃' to "_3", '₄' to "_4",
            '₅' to "_5", '₆' to "_6", '₇' to "_7", '₈' to "_8", '₉' to "_9",
            'ₙ' to "_n", 'ₖ' to "_k", 'ₜ' to "_t", 'ₘ' to "_m",
            '¹' to "^1", '⁴' to "^4", 'ⁿ' to "^n", 'ᵀ' to "^T"
        )
    }
}
