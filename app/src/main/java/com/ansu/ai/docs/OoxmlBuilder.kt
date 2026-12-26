package com.ansu.ai.docs

import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Pure-Kotlin generator for valid minimal OOXML Office archives (`.docx`, `.xlsx`, `.pptx`),
 * plus RFC 4180 `.csv`, printable `.html`, and `.md` reports.
 * Zero paid APIs or external JAR dependencies; full UTF-8 (including Devanagari/Hindi) support.
 */
object OoxmlBuilder {

    private val NUMERIC_REGEX = Regex("""^-?(0|[1-9]\d*)(\.\d+)?$""")
    private val INVALID_SHEET_CHARS = Regex("""[:\\/?*\[\]]""")
    private val UNSAFE_FILE_CHARS = Regex("""[^a-zA-Z0-9._-]+""")

    /**
     * Escapes XML special characters and strips illegal XML 1.0 control bytes while
     * preserving all printable Unicode (including Hindi/Devanagari).
     */
    fun escapeXml(text: String): String = buildString(text.length + 16) {
        for (ch in text) {
            when {
                ch == '&' -> append("&amp;")
                ch == '<' -> append("&lt;")
                ch == '>' -> append("&gt;")
                ch == '"' -> append("&quot;")
                ch == '\'' -> append("&apos;")
                ch == '\t' || ch == '\n' || ch == '\r' -> append(ch)
                ch.code < 0x20 || ch.code == 0xFFFE || ch.code == 0xFFFF -> Unit
                else -> append(ch)
            }
        }
    }

    /**
     * Sanitizes a document title into a safe filename stem (no extension).
     */
    fun sanitizeFileBase(rawName: String, fallback: String = "document"): String {
        val cleaned = rawName.trim()
            .replace(UNSAFE_FILE_CHARS, "_")
            .trim('_', '.', '-')
        return cleaned.ifEmpty { fallback }.take(64)
    }

    /**
     * Builds a valid OOXML Word document (`.docx`) supporting title, `#`/`##`/`###` headings,
     * `-`/`*`/`•` bullet items, blank line spacing, and full UTF-8 text.
     */
    fun buildDocx(title: String, content: String): ByteArray {
        val cleanTitle = title.trim().ifEmpty { "Document" }
        val bodyParagraphs = buildString {
            append(docxParagraph(cleanTitle, style = "Title"))
            val lines = content.replace("\r\n", "\n").replace('\r', '\n').lines()
            for (rawLine in lines) {
                val trimmed = rawLine.trim()
                when {
                    trimmed.isEmpty() -> append("<w:p/>")
                    trimmed.startsWith("### ") -> append(docxParagraph(trimmed.removePrefix("### ").trim(), style = "Heading3"))
                    trimmed.startsWith("## ") -> append(docxParagraph(trimmed.removePrefix("## ").trim(), style = "Heading2"))
                    trimmed.startsWith("# ") -> append(docxParagraph(trimmed.removePrefix("# ").trim(), style = "Heading1"))
                    trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ") -> {
                        val bulletText = "• " + trimmed.drop(2).trim()
                        append(docxParagraph(bulletText, style = "Normal", indentLeft = 360))
                    }
                    else -> append(docxParagraph(rawLine, style = "Normal"))
                }
            }
        }

        val contentTypes = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
              <Override PartName="/word/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.styles+xml"/>
            </Types>
        """.trimIndent()

        val rootRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
            </Relationships>
        """.trimIndent()

        val docRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
            </Relationships>
        """.trimIndent()

        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:styles xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:style w:type="paragraph" w:default="1" w:styleId="Normal">
                <w:name w:val="Normal"/>
                <w:rPr><w:sz w:val="22"/><w:color w:val="1E293B"/></w:rPr>
                <w:pPr><w:spacing w:after="120" w:line="276" w:lineRule="auto"/></w:pPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Title">
                <w:name w:val="Title"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:before="120" w:after="240"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="44"/><w:color w:val="0F172A"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading1">
                <w:name w:val="heading 1"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:before="240" w:after="100"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="32"/><w:color w:val="0284C7"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading2">
                <w:name w:val="heading 2"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:before="200" w:after="80"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="28"/><w:color w:val="0F172A"/></w:rPr>
              </w:style>
              <w:style w:type="paragraph" w:styleId="Heading3">
                <w:name w:val="heading 3"/>
                <w:basedOn w:val="Normal"/>
                <w:pPr><w:spacing w:before="160" w:after="60"/></w:pPr>
                <w:rPr><w:b/><w:sz w:val="24"/><w:color w:val="334155"/></w:rPr>
              </w:style>
            </w:styles>
        """.trimIndent()

        val documentXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                $bodyParagraphs
                <w:sectPr>
                  <w:pgSz w:w="11906" w:h="16838"/>
                  <w:pgMar w:top="1440" w:right="1440" w:bottom="1440" w:left="1440" w:header="708" w:footer="708" w:gutter="0"/>
                </w:sectPr>
              </w:body>
            </w:document>
        """.trimIndent()

        return zipEntries(
            "[Content_Types].xml" to contentTypes,
            "_rels/.rels" to rootRels,
            "word/document.xml" to documentXml,
            "word/_rels/document.xml.rels" to docRels,
            "word/styles.xml" to stylesXml
        )
    }

    /**
     * Builds a valid OOXML Excel workbook (`.xlsx`) using `inlineStr` for text cells
     * and `<v>` numeric cells for finite numbers.
     */
    fun buildXlsx(
        title: String,
        headers: List<String>,
        rows: List<List<String>>
    ): ByteArray {
        val sheetName = title.replace(INVALID_SHEET_CHARS, " ")
            .trim()
            .ifEmpty { "Sheet1" }
            .take(31)

        val rowsXml = buildString {
            var rowNum = 1
            if (headers.isNotEmpty()) {
                append("""<row r="$rowNum">""")
                headers.forEachIndexed { idx, header ->
                    val ref = "${columnLetter(idx)}$rowNum"
                    append("""<c r="$ref" s="1" t="inlineStr"><is><t xml:space="preserve">${escapeXml(header)}</t></is></c>""")
                }
                append("</row>\n")
                rowNum++
            }
            for (row in rows) {
                append("""<row r="$rowNum">""")
                row.forEachIndexed { idx, value ->
                    val ref = "${columnLetter(idx)}$rowNum"
                    val trimmed = value.trim()
                    if (isNumericCell(trimmed)) {
                        append("""<c r="$ref"><v>$trimmed</v></c>""")
                    } else {
                        append("""<c r="$ref" t="inlineStr"><is><t xml:space="preserve">${escapeXml(value)}</t></is></c>""")
                    }
                }
                append("</row>\n")
                rowNum++
            }
        }

        val contentTypes = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/>
              <Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/>
              <Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/>
            </Types>
        """.trimIndent()

        val rootRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/>
            </Relationships>
        """.trimIndent()

        val workbookRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/>
            </Relationships>
        """.trimIndent()

        val workbookXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"
                      xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships">
              <sheets>
                <sheet name="${escapeXml(sheetName)}" sheetId="1" r:id="rId1"/>
              </sheets>
            </workbook>
        """.trimIndent()

        val stylesXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <fonts count="2">
                <font><sz val="11"/><name val="Calibri"/><color rgb="FF0F172A"/></font>
                <font><b/><sz val="11"/><name val="Calibri"/><color rgb="FFFFFFFF"/></font>
              </fonts>
              <fills count="3">
                <fill><patternFill patternType="none"/></fill>
                <fill><patternFill patternType="gray125"/></fill>
                <fill><patternFill patternType="solid"><fgColor rgb="FF0284C7"/><bgColor indexed="64"/></patternFill></fill>
              </fills>
              <borders count="1">
                <border><left/><right/><top/><bottom/><diagonal/></border>
              </borders>
              <cellStyleXfs count="1">
                <xf numFmtId="0" fontId="0" fillId="0" borderId="0"/>
              </cellStyleXfs>
              <cellXfs count="2">
                <xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>
                <xf numFmtId="0" fontId="1" fillId="2" borderId="0" xfId="0" applyFont="1" applyFill="1"/>
              </cellXfs>
            </styleSheet>
        """.trimIndent()

        val sheetXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">
              <sheetData>
                $rowsXml
              </sheetData>
            </worksheet>
        """.trimIndent()

        return zipEntries(
            "[Content_Types].xml" to contentTypes,
            "_rels/.rels" to rootRels,
            "xl/workbook.xml" to workbookXml,
            "xl/_rels/workbook.xml.rels" to workbookRels,
            "xl/worksheets/sheet1.xml" to sheetXml,
            "xl/styles.xml" to stylesXml
        )
    }

    /**
     * Builds a valid minimal OOXML PowerPoint presentation (`.pptx`) with modern widescreen
     * dark-slate slides, cyan accent headers, and UTF-8 bullet shapes.
     */
    fun buildPptx(
        title: String,
        slides: List<Pair<String, List<String>>>
    ): ByteArray {
        val cleanTitle = title.trim().ifEmpty { "Presentation" }
        val effectiveSlides = if (slides.isEmpty()) {
            listOf(cleanTitle to listOf("Created with Ansu AI Document Studio"))
        } else {
            slides
        }

        val slideOverrides = effectiveSlides.indices.joinToString("\n  ") { i ->
            val n = i + 1
            """<Override PartName="/ppt/slides/slide$n.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slide+xml"/>"""
        }

        val contentTypes = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
              <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
              <Default Extension="xml" ContentType="application/xml"/>
              <Override PartName="/ppt/presentation.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.presentation.main+xml"/>
              <Override PartName="/ppt/slideMasters/slideMaster1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideMaster+xml"/>
              <Override PartName="/ppt/slideLayouts/slideLayout1.xml" ContentType="application/vnd.openxmlformats-officedocument.presentationml.slideLayout+xml"/>
              <Override PartName="/ppt/theme/theme1.xml" ContentType="application/vnd.openxmlformats-officedocument.theme+xml"/>
              $slideOverrides
            </Types>
        """.trimIndent()

        val rootRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="ppt/presentation.xml"/>
            </Relationships>
        """.trimIndent()

        val sldIdLst = effectiveSlides.indices.joinToString("\n    ") { i ->
            val id = 256 + i
            val rId = "rId${i + 3}"
            """<p:sldId id="$id" r:id="$rId"/>"""
        }

        val presentationXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:presentation xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                            xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                            xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
              <p:sldMasterIdLst>
                <p:sldMasterId id="2147483648" r:id="rId1"/>
              </p:sldMasterIdLst>
              <p:sldIdLst>
                $sldIdLst
              </p:sldIdLst>
              <p:sldSz cx="12192000" cy="6858000"/>
              <p:notesSz cx="6858000" cy="9144000"/>
            </p:presentation>
        """.trimIndent()

        val slideRelsInPres = effectiveSlides.indices.joinToString("\n  ") { i ->
            val n = i + 1
            """<Relationship Id="rId${i + 3}" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slide" Target="slides/slide$n.xml"/>"""
        }

        val presentationRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="slideMasters/slideMaster1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="theme/theme1.xml"/>
              $slideRelsInPres
            </Relationships>
        """.trimIndent()

        val slideMasterXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sldMaster xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                         xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                         xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
              <p:cSld>
                <p:spTree>
                  <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
                  <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
                </p:spTree>
              </p:cSld>
              <p:clrMap bg1="dk1" tx1="lt1" bg2="dk2" tx2="lt2" accent1="accent1" accent2="accent2" accent3="accent3" accent4="accent4" accent5="accent5" accent6="accent6" hlink="hlink" folHlink="folHlink"/>
              <p:sldLayoutIdLst>
                <p:sldLayoutId id="2147483649" r:id="rId1"/>
              </p:sldLayoutIdLst>
              <p:txStyles><p:titleStyle/><p:bodyStyle/><p:otherStyle/></p:txStyles>
            </p:sldMaster>
        """.trimIndent()

        val slideMasterRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
              <Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/theme" Target="../theme/theme1.xml"/>
            </Relationships>
        """.trimIndent()

        val slideLayoutXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sldLayout xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                         xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                         xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main"
                         type="blank" preserve="1">
              <p:cSld name="Blank">
                <p:spTree>
                  <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
                  <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>
                </p:spTree>
              </p:cSld>
              <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
            </p:sldLayout>
        """.trimIndent()

        val slideLayoutRels = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideMaster" Target="../slideMasters/slideMaster1.xml"/>
            </Relationships>
        """.trimIndent()

        val themeXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <a:theme xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main" name="Ansu Theme">
              <a:themeElements>
                <a:clrScheme name="Ansu">
                  <a:dk1><a:srgbClr val="0F172A"/></a:dk1>
                  <a:lt1><a:srgbClr val="F8FAFC"/></a:lt1>
                  <a:dk2><a:srgbClr val="1E293B"/></a:dk2>
                  <a:lt2><a:srgbClr val="CBD5E1"/></a:lt2>
                  <a:accent1><a:srgbClr val="00E5FF"/></a:accent1>
                  <a:accent2><a:srgbClr val="818CF8"/></a:accent2>
                  <a:accent3><a:srgbClr val="34D399"/></a:accent3>
                  <a:accent4><a:srgbClr val="FBBF24"/></a:accent4>
                  <a:accent5><a:srgbClr val="F87171"/></a:accent5>
                  <a:accent6><a:srgbClr val="38BDF8"/></a:accent6>
                  <a:hlink><a:srgbClr val="38BDF8"/></a:hlink>
                  <a:folHlink><a:srgbClr val="818CF8"/></a:folHlink>
                </a:clrScheme>
                <a:fontScheme name="AnsuFonts">
                  <a:majorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:majorFont>
                  <a:minorFont><a:latin typeface="Calibri"/><a:ea typeface=""/><a:cs typeface=""/></a:minorFont>
                </a:fontScheme>
                <a:fmtScheme name="AnsuFmt">
                  <a:fillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:fillStyleLst>
                  <a:lnStyleLst><a:ln w="9525"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="19050"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln><a:ln w="25400"><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:ln></a:lnStyleLst>
                  <a:effectStyleLst><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle><a:effectStyle><a:effectLst/></a:effectStyle></a:effectStyleLst>
                  <a:bgFillStyleLst><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill><a:solidFill><a:schemeClr val="phClr"/></a:solidFill></a:bgFillStyleLst>
                </a:fmtScheme>
              </a:themeElements>
            </a:theme>
        """.trimIndent()

        val entries = mutableListOf(
            "[Content_Types].xml" to contentTypes,
            "_rels/.rels" to rootRels,
            "ppt/presentation.xml" to presentationXml,
            "ppt/_rels/presentation.xml.rels" to presentationRels,
            "ppt/slideMasters/slideMaster1.xml" to slideMasterXml,
            "ppt/slideMasters/_rels/slideMaster1.xml.rels" to slideMasterRels,
            "ppt/slideLayouts/slideLayout1.xml" to slideLayoutXml,
            "ppt/slideLayouts/_rels/slideLayout1.xml.rels" to slideLayoutRels,
            "ppt/theme/theme1.xml" to themeXml
        )

        val slideRelsXml = """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
              <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/slideLayout" Target="../slideLayouts/slideLayout1.xml"/>
            </Relationships>
        """.trimIndent()

        effectiveSlides.forEachIndexed { index, (slideTitle, bullets) ->
            val n = index + 1
            entries.add(
                "ppt/slides/slide$n.xml" to buildSlideXml(
                    deckTitle = cleanTitle,
                    slideTitle = slideTitle,
                    bullets = bullets,
                    slideNumber = n,
                    totalSlides = effectiveSlides.size
                )
            )
            entries.add("ppt/slides/_rels/slide$n.xml.rels" to slideRelsXml)
        }

        return zipEntries(*entries.toTypedArray())
    }

    /**
     * Builds an RFC 4180 escaped UTF-8 CSV file.
     */
    fun buildCsv(headers: List<String>, rows: List<List<String>>): ByteArray {
        val out = StringBuilder()
        if (headers.isNotEmpty()) {
            out.append(headers.joinToString(",") { escapeCsvField(it) }).append("\r\n")
        }
        for (row in rows) {
            out.append(row.joinToString(",") { escapeCsvField(it) }).append("\r\n")
        }
        return out.toString().toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Builds a clean printable responsive HTML document.
     */
    fun buildHtmlDocument(title: String, content: String): ByteArray {
        val safeTitle = escapeXml(title.trim().ifEmpty { "Document" })
        val bodyHtml = buildString {
            val lines = content.replace("\r\n", "\n").replace('\r', '\n').lines()
            var inList = false
            for (rawLine in lines) {
                val trimmed = rawLine.trim()
                val isBullet = trimmed.startsWith("- ") || trimmed.startsWith("* ") || trimmed.startsWith("• ")
                if (!isBullet && inList) {
                    append("</ul>\n")
                    inList = false
                }
                when {
                    trimmed.isEmpty() -> Unit
                    trimmed.startsWith("### ") -> append("<h3>${escapeXml(trimmed.removePrefix("### ").trim())}</h3>\n")
                    trimmed.startsWith("## ") -> append("<h2>${escapeXml(trimmed.removePrefix("## ").trim())}</h2>\n")
                    trimmed.startsWith("# ") -> append("<h1>${escapeXml(trimmed.removePrefix("# ").trim())}</h1>\n")
                    isBullet -> {
                        if (!inList) {
                            append("<ul>\n")
                            inList = true
                        }
                        append("  <li>${escapeXml(trimmed.drop(2).trim())}</li>\n")
                    }
                    else -> append("<p>${escapeXml(rawLine)}</p>\n")
                }
            }
            if (inList) append("</ul>\n")
        }

        val html = """
            <!DOCTYPE html>
            <html lang="en">
            <head>
              <meta charset="UTF-8" />
              <meta name="viewport" content="width=device-width, initial-scale=1.0" />
              <title>$safeTitle</title>
              <style>
                body {
                  margin: 0;
                  padding: 32px 20px;
                  font-family: -apple-system, BlinkMacSystemFont, "Segoe UI", Roboto, "Noto Sans Devanagari", sans-serif;
                  background: #f8fafc;
                  color: #0f172a;
                  line-height: 1.65;
                }
                main {
                  max-width: 780px;
                  margin: 0 auto;
                  background: #ffffff;
                  border: 1px solid #e2e8f0;
                  border-radius: 16px;
                  padding: 32px;
                  box-shadow: 0 12px 32px rgba(15, 23, 42, 0.06);
                }
                .doc-title {
                  margin: 0 0 18px;
                  padding-bottom: 12px;
                  border-bottom: 3px solid #0284c7;
                  font-size: 28px;
                }
                h1 { font-size: 22px; color: #0284c7; margin-top: 24px; }
                h2 { font-size: 18px; color: #0f172a; margin-top: 20px; }
                h3 { font-size: 15px; color: #334155; margin-top: 16px; }
                ul { padding-left: 22px; }
                li { margin-bottom: 6px; }
                footer { margin-top: 28px; font-size: 12px; color: #64748b; }
                @media print {
                  body { background: #ffffff; padding: 0; }
                  main { box-shadow: none; border: none; padding: 12px; }
                }
              </style>
            </head>
            <body>
              <main>
                <h1 class="doc-title">$safeTitle</h1>
                $bodyHtml
                <footer>Generated by Ansu AI Document Studio</footer>
              </main>
            </body>
            </html>
        """.trimIndent()
        return html.toByteArray(StandardCharsets.UTF_8)
    }

    /**
     * Builds a clean UTF-8 Markdown report.
     */
    fun buildMarkdown(title: String, content: String): ByteArray {
        val cleanTitle = title.trim().ifEmpty { "Document" }
        val md = buildString {
            append("# ").append(cleanTitle).append("\n\n")
            append(content.trim()).append("\n")
        }
        return md.toByteArray(StandardCharsets.UTF_8)
    }

    private fun docxParagraph(text: String, style: String, indentLeft: Int = 0): String {
        val indXml = if (indentLeft > 0) """<w:ind w:left="$indentLeft"/>""" else ""
        return """
            <w:p>
              <w:pPr><w:pStyle w:val="$style"/>$indXml</w:pPr>
              <w:r><w:t xml:space="preserve">${escapeXml(text)}</w:t></w:r>
            </w:p>
        """.trimIndent()
    }

    private fun buildSlideXml(
        deckTitle: String,
        slideTitle: String,
        bullets: List<String>,
        slideNumber: Int,
        totalSlides: Int
    ): String {
        val bulletParagraphs = if (bullets.isEmpty()) {
            """<a:p><a:r><a:rPr lang="en-US" sz="2000"><a:solidFill><a:srgbClr val="CBD5E1"/></a:solidFill></a:rPr><a:t> </a:t></a:r></a:p>"""
        } else {
            bullets.joinToString("\n") { line ->
                """
                <a:p>
                  <a:pPr marL="228600" indent="-228600"><a:spcAft><a:spcPts val="1200"/></a:spcAft></a:pPr>
                  <a:r>
                    <a:rPr lang="en-US" sz="2000"><a:solidFill><a:srgbClr val="E2E8F0"/></a:solidFill></a:rPr>
                    <a:t>• ${escapeXml(line.trim())}</a:t>
                  </a:r>
                </a:p>
                """.trimIndent()
            }
        }

        val footerText = "${escapeXml(deckTitle)}  •  $slideNumber / $totalSlides"

        return """
            <?xml version="1.0" encoding="UTF-8" standalone="yes"?>
            <p:sld xmlns:a="http://schemas.openxmlformats.org/drawingml/2006/main"
                   xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"
                   xmlns:p="http://schemas.openxmlformats.org/presentationml/2006/main">
              <p:cSld>
                <p:bg>
                  <p:bgPr>
                    <a:solidFill><a:srgbClr val="0F172A"/></a:solidFill>
                    <a:effectLst/>
                  </p:bgPr>
                </p:bg>
                <p:spTree>
                  <p:nvGrpSpPr><p:cNvPr id="1" name=""/><p:cNvGrpSpPr/><p:nvPr/></p:nvGrpSpPr>
                  <p:grpSpPr><a:xfrm><a:off x="0" y="0"/><a:ext cx="0" cy="0"/><a:chOff x="0" y="0"/><a:chExt cx="0" cy="0"/></a:xfrm></p:grpSpPr>

                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="2" name="Accent Bar"/><p:cNvSpPr/><p:nvPr/></p:nvSpPr>
                    <p:spPr>
                      <a:xfrm><a:off x="685800" y="548640"/><a:ext cx="1371600" cy="76200"/></a:xfrm>
                      <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                      <a:solidFill><a:srgbClr val="00E5FF"/></a:solidFill>
                      <a:ln><a:noFill/></a:ln>
                    </p:spPr>
                  </p:sp>

                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="3" name="Title"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
                    <p:spPr>
                      <a:xfrm><a:off x="685800" y="762000"/><a:ext cx="10820400" cy="914400"/></a:xfrm>
                      <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                    </p:spPr>
                    <p:txBody>
                      <a:bodyPr wrap="square"/>
                      <a:lstStyle/>
                      <a:p>
                        <a:r>
                          <a:rPr lang="en-US" sz="3400" b="1"><a:solidFill><a:srgbClr val="F8FAFC"/></a:solidFill></a:rPr>
                          <a:t>${escapeXml(slideTitle)}</a:t>
                        </a:r>
                      </a:p>
                    </p:txBody>
                  </p:sp>

                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="4" name="Content"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
                    <p:spPr>
                      <a:xfrm><a:off x="685800" y="1905000"/><a:ext cx="10820400" cy="4000000"/></a:xfrm>
                      <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                    </p:spPr>
                    <p:txBody>
                      <a:bodyPr wrap="square"/>
                      <a:lstStyle/>
                      $bulletParagraphs
                    </p:txBody>
                  </p:sp>

                  <p:sp>
                    <p:nvSpPr><p:cNvPr id="5" name="Footer"/><p:cNvSpPr txBox="1"/><p:nvPr/></p:nvSpPr>
                    <p:spPr>
                      <a:xfrm><a:off x="685800" y="6172200"/><a:ext cx="10820400" cy="381000"/></a:xfrm>
                      <a:prstGeom prst="rect"><a:avLst/></a:prstGeom>
                    </p:spPr>
                    <p:txBody>
                      <a:bodyPr wrap="square"/>
                      <a:lstStyle/>
                      <a:p>
                        <a:r>
                          <a:rPr lang="en-US" sz="1200"><a:solidFill><a:srgbClr val="64748B"/></a:solidFill></a:rPr>
                          <a:t>$footerText</a:t>
                        </a:r>
                      </a:p>
                    </p:txBody>
                  </p:sp>
                </p:spTree>
              </p:cSld>
              <p:clrMapOvr><a:masterClrMapping/></p:clrMapOvr>
            </p:sld>
        """.trimIndent()
    }

    private fun escapeCsvField(raw: String): String {
        val needsQuote = raw.contains(',') || raw.contains('"') || raw.contains('\n') || raw.contains('\r')
        return if (needsQuote) {
            "\"" + raw.replace("\"", "\"\"") + "\""
        } else {
            raw
        }
    }

    private fun isNumericCell(trimmed: String): Boolean {
        if (trimmed.isEmpty() || !NUMERIC_REGEX.matches(trimmed)) return false
        val parsed = trimmed.toDoubleOrNull() ?: return false
        return parsed.isFinite() && trimmed.length <= 15
    }

    private fun columnLetter(zeroBasedIndex: Int): String {
        var idx = zeroBasedIndex
        val sb = StringBuilder()
        while (idx >= 0) {
            sb.append(('A'.code + (idx % 26)).toChar())
            idx = (idx / 26) - 1
        }
        return sb.reverse().toString()
    }

    private fun zipEntries(vararg entries: Pair<String, String>): ByteArray {
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for ((path, xml) in entries) {
                zos.putNextEntry(ZipEntry(path))
                zos.write(xml.toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }
}
