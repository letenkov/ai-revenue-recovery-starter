package recovery;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.text.PDFTextStripper;

import javax.xml.stream.*;
import java.io.*;
import java.util.*;
import java.util.zip.ZipInputStream;

import static recovery.Snapshot.require;

/** One immutable segment per PDF page or Word paragraph, in source order. */
record ContractText(List<String> segments) {
    private static final int MAX_CHARS = 1_000_000;
    private static final String WORD = "http://schemas.openxmlformats.org/wordprocessingml/2006/main";
    private static final String TYPES = "http://schemas.openxmlformats.org/package/2006/content-types";
    private static final String MIME = "application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml";

    ContractText {
        segments = List.copyOf(segments);
    }

    String text() { return String.join("\n", segments); }

    String locator(String name, int start, int length) {
        int offset = 0;
        for (int i = 0; i < segments.size(); i++) {
            int end = offset + segments.get(i).length();
            if (start >= offset && start + length <= end)
                return (name.endsWith(".pdf") ? "page:" : "paragraph:") + (i + 1);
            offset = end + 1;
        }
        throw new Csv.Invalid("INVALID_SPAN", 0);
    }

    static ContractText extract(String name, byte[] bytes) {
        try {
            var result = name.endsWith(".pdf") ? pdf(bytes) : docx(bytes);
            require(result.segments.stream().noneMatch(s -> s.contains("\0")), "DOCUMENT");
            return result;
        } catch (Csv.Invalid e) {
            throw e;
        } catch (IOException | XMLStreamException | RuntimeException e) {
            throw new Csv.Invalid("DOCUMENT", 0);
        }
    }

    private static ContractText pdf(byte[] data) throws IOException {
        require(Arrays.equals(Arrays.copyOf(data, 5), "%PDF-".getBytes(java.nio.charset.StandardCharsets.US_ASCII)), "PDF");
        try (var doc = Loader.loadPDF(data)) {
            require(!doc.isEncrypted() && doc.getNumberOfPages() > 0 && doc.getNumberOfPages() <= 250, "PDF");
            var pages = new ArrayList<>(Collections.nCopies(doc.getNumberOfPages(), ""));
            var buffer = new StringBuilder();
            var stripper = new PDFTextStripper() {
                int start;
                @Override protected void endPage(PDPage page) throws IOException {
                    super.endPage(page);
                    pages.set(getCurrentPageNo() - 1, buffer.substring(start));
                    start = buffer.length();
                }
            };
            stripper.setLineSeparator("\n");
            stripper.setPageEnd("");
            stripper.writeText(doc, new Writer() {
                public void write(char[] chars, int off, int len) {
                    require(buffer.length() + len <= MAX_CHARS, "DOCUMENT_SIZE");
                    buffer.append(chars, off, len);
                }
                public void flush() {}
                public void close() {}
            });
            return new ContractText(pages);
        }
    }

    private static ContractText docx(byte[] data) throws IOException, XMLStreamException {
        var seen = new HashSet<String>();
        byte[] types = null, body = null;
        int remaining = 10_000_000;
        try (var zip = new ZipInputStream(new ByteArrayInputStream(data))) {
            for (var entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                String name = entry.getName();
                require(seen.size() < 512 && seen.add(name) && !name.startsWith("/") && !name.contains("../")
                        && !name.contains("\\") && !name.toLowerCase(Locale.ROOT).endsWith("vbaproject.bin"), "DOCX");
                byte[] part = zip.readNBytes(remaining + 1);
                remaining -= part.length;
                require(remaining >= 0, "DOCX_SIZE");
                if (name.equals("[Content_Types].xml")) types = part;
                if (name.equals("word/document.xml")) body = part;
            }
        }
        require(types != null && body != null, "DOCX");
        var factory = XMLInputFactory.newDefaultFactory();
        factory.setProperty(XMLInputFactory.SUPPORT_DTD, false);
        factory.setProperty(XMLInputFactory.IS_SUPPORTING_EXTERNAL_ENTITIES, false);
        var xml = factory.createXMLStreamReader(new ByteArrayInputStream(types));
        boolean valid = false;
        while (xml.hasNext()) {
            int event = xml.next();
            require(event != XMLStreamConstants.DTD, "DOCX");
            if (event == XMLStreamConstants.START_ELEMENT && TYPES.equals(xml.getNamespaceURI())
                    && xml.getLocalName().equals("Override") && "/word/document.xml".equals(xml.getAttributeValue(null,"PartName"))) {
                require(!valid && MIME.equals(xml.getAttributeValue(null,"ContentType")), "DOCX_TYPE");
                valid = true;
            }
        }
        xml.close();
        require(valid, "DOCX_TYPE");
        return paragraphs(factory.createXMLStreamReader(new ByteArrayInputStream(body)));
    }

    private static ContractText paragraphs(XMLStreamReader xml) throws XMLStreamException {
        var paragraphs = new ArrayList<String>();
        StringBuilder current = null;
        int depth = 0, length = 0;
        boolean body = false;
        while (xml.hasNext()) {
            int event = xml.next();
            require(event != XMLStreamConstants.DTD, "DOCX");
            if (event == XMLStreamConstants.START_ELEMENT) {
                require(++depth <= 100, "DOCX_DEPTH");
                boolean word = WORD.equals(xml.getNamespaceURI());
                String tag = xml.getLocalName();
                if (depth == 1) require(word && tag.equals("document"), "DOCX");
                if (!word) continue;
                if (depth == 2 && tag.equals("body")) body = true;
                if (!body) continue;
                if (tag.equals("p")) {
                    require(current == null && paragraphs.size() < 20_000, "DOCX_PARAGRAPH");
                    current = new StringBuilder();
                } else if (current != null) {
                    switch (tag) {
                        case "t" -> { current.append(xml.getElementText()); depth--; }
                        case "tab" -> current.append('\t');
                        case "br", "cr" -> current.append('\n');
                    }
                    require(length + current.length() <= MAX_CHARS, "DOCUMENT_SIZE");
                }
            } else if (event == XMLStreamConstants.END_ELEMENT) {
                if (depth == 2) body = false;
                if (current != null && WORD.equals(xml.getNamespaceURI()) && xml.getLocalName().equals("p")) {
                    paragraphs.add(current.toString());
                    length += current.length();
                    current = null;
                }
                depth--;
            }
        }
        xml.close();
        require(!paragraphs.isEmpty(), "DOCX");
        return new ContractText(paragraphs);
    }
}
