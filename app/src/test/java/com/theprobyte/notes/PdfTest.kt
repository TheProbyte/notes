package com.theprobyte.notes

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.util.Calendar
import java.util.zip.Deflater

/** A PDF made here the way Samsung Notes makes them, read back into a note. */
class PdfTest {
    private fun deflate(b: ByteArray): ByteArray {
        val d = Deflater(); d.setInput(b); d.finish()
        val out = ByteArrayOutputStream(); val buf = ByteArray(4096)
        while (!d.finished()) out.write(buf, 0, d.deflate(buf))
        return out.toByteArray()
    }

    /** Codes for "words" in the two-byte font (a letter's code is its place in the alphabet; a space is 32). */
    private fun cid(s: String) = "<" + s.map { c -> "%04X".format(if (c == ' ') 32 else c - 'a' + 1) }.joinToString("") + ">"

    private fun pdf(): ByteArray {
        val objs = ArrayList<ByteArray>()
        fun add(s: String) = objs.add(s.toByteArray(Charsets.ISO_8859_1))
        fun stream(dict: String, data: ByteArray) = objs.add(("$dict /Length ${data.size} >>\nstream\n").toByteArray(Charsets.ISO_8859_1) + data + "\nendstream".toByteArray())
        val line = "a".repeat(52)
        val content = """
            q /SPenSDK_PAGE_BACKGROUND BMC q 600 0 0 800 0 0 cm /Bg Do Q EMC
            q .2 .2 .2 rg .2 .2 .2 RG .25 w BT 1 0 0 1 265 760 Tm /F1 20 Tf 2 Tr (Packing) Tj ET Q
            q 0 0 0 rg BT 1 0 0 1 30 720 Tm /F1 20 Tf 0 Tr ($line) Tj ET Q
            q 0 0 0 rg BT 1 0 0 1 30 693 Tm /F1 20 Tf (wrapped words.) Tj ET Q
            q 1 .5 .8 rg 30 633 60 27 re f* Q
            q 0 0 0 rg .25 w BT 1 0 0 1 30 639 Tm /F1 20 Tf 2 Tr (Pink:) Tj ET Q
            q 0 0 0 rg 0 w BT 1 0 0 1 80 639 Tm /F1 20 Tf 0 Tr ( happy) Tj ET Q
            q 1 0 0 1 0 0 cm 200 0 0 150 200 460 cm /Photo Do Q
            q 0 0 0 rg BT 1 0 0 1 30 420 Tm /F2 20 Tf ${cid("hi there")} Tj ET Q
            q 4 0 0 4 40 396 cm /Dot Do Q
            q 0 0 0 rg BT 1 0 0 1 60 393 Tm /F1 20 Tf (Tent) Tj ET Q
            q 42 371 5 5 re f Q
            q 0 0 0 rg BT 1 0 0 1 60 366 Tm /F1 20 Tf (Stove) Tj ET Q
            q 0 0 0 rg BT 1 0 0 1 30 339 Tm /F1 20 Tf (\225 Map) Tj ET Q
        """.trimIndent()
        add("<< /Type /Catalog /Pages 2 0 R >>")                                                   // 1
        add("<< /Type /Pages /Kids [3 0 R] /Count 1 >>")                                           // 2
        add("<< /Type /Page /Parent 2 0 R /MediaBox [0 0 600 800] /Contents 4 0 R /Resources << /Font << /F1 5 0 R /F2 6 0 R >> /XObject << /Bg 8 0 R /Photo 9 0 R /Dot 10 0 R >> >> >>") // 3
        stream("<< /Filter /FlateDecode", deflate(content.toByteArray(Charsets.ISO_8859_1)))      // 4
        add("<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica /FirstChar 32 /LastChar 255 /Widths [${(32..255).joinToString(" ") { "500" }}] /Encoding /WinAnsiEncoding >>") // 5
        add("<< /Type /Font /Subtype /Type0 /BaseFont /Roboto-Regular /Encoding /Identity-H /DescendantFonts [<< /Type /Font /Subtype /CIDFontType2 /DW 500 >>] /ToUnicode 7 0 R >>") // 6
        stream("<<", "begincmap 1 begincodespacerange <0000> <FFFF> endcodespacerange 1 beginbfchar <0020> <0020> endbfchar 1 beginbfrange <0001> <001A> <0061> endbfrange endcmap".toByteArray()) // 7
        stream("<< /Type /XObject /Subtype /Image /Width 1 /Height 1 /BitsPerComponent 8 /ColorSpace /DeviceRGB /Filter /FlateDecode", deflate(byteArrayOf(0x77, 0xB6.toByte(), 0x8E.toByte()))) // 8
        stream("<< /Type /XObject /Subtype /Image /Width 4 /Height 3 /BitsPerComponent 8 /ColorSpace /DeviceRGB /Filter /DCTDecode", byteArrayOf(-1, -40, -1, -39)) // 9
        stream("<< /Filter /FlateDecode", deflate("/data/bullet_0x1.png".toByteArray()))          // 10: Samsung's bullet, its picture missing
        val out = ByteArrayOutputStream()
        out.write("%PDF-1.7\n".toByteArray())
        for ((i, o) in objs.withIndex()) { out.write("${i + 1} 0 obj\n".toByteArray()); out.write(o); out.write("\nendobj\n".toByteArray()) }
        out.write("trailer\n<< /Root 1 0 R /Size ${objs.size + 1} >>\n%%EOF\n".toByteArray())
        return out.toByteArray()
    }

    private fun result(): PdfNotes.Result {
        val doc = Pdf.read(pdf())
        return PdfNotes.build(doc, "Trip_230904_231041.pdf", 0L) { im ->
            Pdf.head(im.stream!!, 3)?.let { b -> Pdf.rgb((b[0].toInt() and 0xFF) / 255f, (b[1].toInt() and 0xFF) / 255f, (b[2].toInt() and 0xFF) / 255f) }
        }
    }

    @Test fun theFileNameGivesTheTitleAndDate() {
        val r = result()
        assertEquals("Trip", r.title)
        val c = Calendar.getInstance().apply { timeInMillis = r.created }
        assertEquals(2023, c.get(Calendar.YEAR)); assertEquals(Calendar.SEPTEMBER, c.get(Calendar.MONTH)); assertEquals(4, c.get(Calendar.DAY_OF_MONTH))
        assertEquals(23, c.get(Calendar.HOUR_OF_DAY)); assertEquals(10, c.get(Calendar.MINUTE))
        assertEquals("Groceries" to 5L, PdfNotes.nameOf("Groceries.pdf", 5L))
    }

    @Test fun wordsComeBackAsTheyWere() {
        val parts = result().parts
        val head = parts[0] as PdfNotes.Part.Words
        assertEquals("Packing", head.text)
        assertEquals(Block.H2, head.style)
        val words = parts[1] as PdfNotes.Part.Words
        // A line that only broke for the page's width joins up; the empty line between paragraphs stays.
        assertEquals("a".repeat(52) + " wrapped words.\n\nPink: happy", words.text)
        val pink = words.text.indexOf("Pink:")
        assertTrue(words.spans.any { it.kind == Span.BOLD && it.start == pink && it.end == pink + 5 })
        assertTrue(words.spans.any { it.kind == Span.HIGHLIGHT && it.start == pink })
        assertTrue(words.spans.none { it.kind == Span.BOLD && it.start < pink })
    }

    @Test fun photosSitAmongTheWords() {
        val parts = result().parts
        val pics = parts[2] as PdfNotes.Part.Pics
        val p = pics.pics.single()
        assertEquals(200f / 600f, p.x, 0.01f)
        assertEquals(200f / 600f, p.w, 0.01f)
        assertEquals("hi there", (parts[3] as PdfNotes.Part.Words).text)
    }

    @Test fun bulletsBecomeAList() {
        val items = result().parts.filterIsInstance<PdfNotes.Part.Items>().single().items
        assertEquals(listOf("Tent", "Stove", "Map"), items.map { it.text })
    }

    @Test fun thePageColourBecomesTheNotes() {
        val r = result()
        assertEquals(4, PdfNotes.nearestColor(r.color)) // teal
        assertEquals(0, PdfNotes.nearestColor(0xFFFFFFFF.toInt()))
        assertEquals(0, PdfNotes.nearestColor(0xFF808080.toInt()))
    }

    @Test fun theNoteHasItAll() {
        var made = 0
        val n = PdfNotes.note(result()) { made++; Attachment(kind = Attachment.IMAGE, file = "x.jpg", w = 4, h = 3) }
        assertEquals("Trip", n.title)
        assertEquals(1, made)
        assertEquals(listOf(Block.TEXT, Block.TEXT, Block.CANVAS, Block.TEXT, Block.LIST), n.blocks.map { it.kind })
        assertEquals(4, n.color)
    }

    @Test fun aFirstLineThatIsTheTitleIsntSaidTwice() {
        val r = PdfNotes.Result("Packing", 0L, result().parts, 0)
        val n = PdfNotes.note(r) { null }
        assertEquals(Block.TEXT, n.blocks[0].kind)
        assertTrue(n.blocks[0].text.startsWith("aaaa"))
    }

    @Test fun brokenFilesDontThrowOut() {
        val doc = Pdf.read("not a pdf at all".toByteArray())
        assertTrue(doc.pages.isEmpty())
    }
}
