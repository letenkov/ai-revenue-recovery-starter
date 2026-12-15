package recovery;

import org.apache.pdfbox.pdmodel.*;
import org.apache.pdfbox.pdmodel.font.*;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.zip.*;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.junit.jupiter.api.Assertions.*;

class ContractTextTest {
    static final String PRICE = "150000.00 RUB includes 100 units, extra 2500.00 RUB";
    static final String BODY = """
            <w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
              <w:body>
                <w:p><w:pPr><w:pStyle w:val="Heading1"/></w:pPr><w:r><w:t>Условия</w:t></w:r></w:p>
                <w:p><w:r><w:t>150000.00</w:t></w:r><w:r><w:t xml:space="preserve"> RUB</w:t></w:r></w:p>
              </w:body>
            </w:document>
            """;

    static byte[] docx(String body) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var zip = new ZipOutputStream(out)) {
            zip.putNextEntry(new ZipEntry("[Content_Types].xml"));
            zip.write("""
                    <Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
                      <Override PartName="/word/document.xml"
                        ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
                    </Types>
                    """.getBytes(UTF_8));
            zip.putNextEntry(new ZipEntry("word/document.xml"));
            zip.write(body.getBytes(UTF_8));
        }
        return out.toByteArray();
    }

    static byte[] pdf(String... pages) throws Exception {
        var out = new ByteArrayOutputStream();
        try (var doc = new PDDocument()) {
            for (String line : pages) {
                var page = new PDPage();
                doc.addPage(page);
                if (line.isEmpty()) continue;
                try (var stream = new PDPageContentStream(doc, page)) {
                    stream.beginText();
                    stream.setFont(new PDType1Font(Standard14Fonts.FontName.HELVETICA), 12);
                    stream.newLineAtOffset(25, 700);
                    stream.showText(line);
                    stream.endText();
                }
            }
            doc.save(out);
        }
        return out.toByteArray();
    }

    @Test void preservesPdfPageNumbersIncludingBlankPages() throws Exception {
        var text = ContractText.extract("a.pdf", pdf("First", "", PRICE));
        assertEquals(3, text.segments().size());
        assertEquals("page:3", text.locator("a.pdf", text.text().indexOf(PRICE), PRICE.length()));
        assertThrows(Csv.Invalid.class, () -> text.locator("a.pdf", 0, text.text().length()));
    }

    @Test void preservesWordParagraphsAndJoinsRuns() throws Exception {
        var text = ContractText.extract("a.docx", docx(BODY));
        assertEquals("Условия\n150000.00 RUB", text.text());
        assertEquals("paragraph:2", text.locator("a.docx", 8, 9));
        assertThrows(Csv.Invalid.class, () -> text.locator("a.docx", 0, 9));
    }

    @Test void rejectsMismatchedTypesAndUnsafeXml() throws Exception {
        byte[] word = docx(BODY);
        assertThrows(Csv.Invalid.class, () -> ContractText.extract("a.pdf", word));
        assertThrows(Csv.Invalid.class, () -> ContractText.extract("a.docx", pdf("First")));
        assertThrows(Csv.Invalid.class, () -> ContractText.extract("a.docx", docx("<root/>")));
        assertThrows(Csv.Invalid.class, () -> ContractText.extract("a.docx", docx("<!DOCTYPE x>" + BODY)));
        assertThrows(Csv.Invalid.class, () -> ContractText.extract("a.docx", docx(" ".repeat(10_000_001))));
    }
}
