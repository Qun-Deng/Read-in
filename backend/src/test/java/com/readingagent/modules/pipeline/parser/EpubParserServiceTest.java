package com.readingagent.modules.pipeline.parser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class EpubParserServiceTest {
    private final EpubParserService parser = new EpubParserService();

    @Test
    void parsesSpineInOrderAndCreatesOverlappingAnchoredChunks() throws Exception {
        byte[] epub = epub();

        List<ParsedChunk> chunks = parser.parse(new ByteArrayInputStream(epub));

        assertThat(chunks).hasSizeGreaterThan(3);
        assertThat(chunks.getFirst().chapterTitle()).isEqualTo("First Chapter");
        assertThat(chunks.getLast().chapterTitle()).isEqualTo("Second Chapter");
        assertThat(chunks).allSatisfy(chunk -> {
            assertThat(chunk.content()).isNotBlank().hasSizeLessThanOrEqualTo(500);
            assertThat(chunk.anchor().chapterTitle()).isEqualTo(chunk.chapterTitle());
            assertThat(chunk.anchor().chunkIndex()).isEqualTo(chunk.chunkIndex());
            assertThat(chunk.anchor().excerpt()).hasSizeLessThanOrEqualTo(50);
            assertThat(chunk.anchor().excerpt()).isEqualTo(
                    chunk.content().substring(0, Math.min(50, chunk.content().length())));
        });
        for (int i = 0; i < chunks.size(); i++) {
            assertThat(chunks.get(i).chunkIndex()).isEqualTo(i);
        }
        ParsedChunk first = chunks.get(0);
        ParsedChunk second = chunks.get(1);
        assertThat(first.chapterTitle()).isEqualTo(second.chapterTitle());
        assertThat(second.content())
                .startsWith(first.content().substring(first.content().length() - 50));
        assertThat(chunks).noneMatch(chunk -> chunk.content().contains("malicious"));
    }

    @Test
    void preservesParagraphNewlinesBetweenBlocks() throws Exception {
        byte[] epub = customEpub(
                "chapter1.xhtml",
                "OEBPS/chapter1.xhtml",
                "<html><head><title>Para</title></head><body><h1>第一章</h1>"
                        + "<p>第一段   正文\u00a0内容。</p><p>第二段正文。</p></body></html>");

        List<ParsedChunk> chunks = parser.parse(new ByteArrayInputStream(epub));

        assertThat(chunks).singleElement().satisfies(chunk ->
                assertThat(chunk.content()).isEqualTo("第一章\n第一段 正文 内容。\n第二段正文。"));
    }

    @Test
    void decodesUrlEncodedChapterHrefsAndStripsFragments() throws Exception {
        byte[] epub = customEpub(
                "Text/Chapter%201%20%E7%AC%AC%E4%B8%80%E7%AB%A0+a.xhtml#start",
                "OEBPS/Text/Chapter 1 第一章+a.xhtml",
                "<html><body><h1>编码章节</h1><p>成功解码路径。</p></body></html>");

        List<ParsedChunk> chunks = parser.parse(new ByteArrayInputStream(epub));

        assertThat(chunks).singleElement().satisfies(chunk -> {
            assertThat(chunk.chapterTitle()).isEqualTo("编码章节");
            assertThat(chunk.content()).contains("成功解码路径。");
        });
    }

    @Test
    void rejectsEncodedPathTraversalInManifestHref() throws Exception {
        byte[] epub = customEpub(
                "%2e%2e/%2e%2e/secret.xhtml",
                "OEBPS/chapter1.xhtml",
                "<html><body><p>irrelevant</p></body></html>");

        assertThatThrownBy(() -> parser.parse(new ByteArrayInputStream(epub)))
                .isInstanceOf(EpubParseException.class)
                .hasMessageContaining("unsafe chapter path");
    }

    private byte[] customEpub(String manifestHref, String zipEntryPath, String xhtml) throws Exception {
        String container = """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """;
        String opf = """
                <?xml version="1.0"?>
                <package xmlns="http://www.idpf.org/opf" version="3.0">
                  <manifest>
                    <item id="c1" href="%s" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="c1"/>
                  </spine>
                </package>
                """.formatted(manifestHref);

        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeStored(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII));
            writeEntry(zip, "META-INF/container.xml", container.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/content.opf", opf.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, zipEntryPath, xhtml.getBytes(StandardCharsets.UTF_8));
            zip.finish();
            return output.toByteArray();
        }
    }

    private byte[] epub() throws Exception {
        String container = """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """;
        String opf = """
                <?xml version="1.0"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <manifest>
                    <item id="chapter1" href="chapter1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="chapter2" href="chapter2.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="chapter1"/>
                    <itemref idref="chapter2"/>
                  </spine>
                </package>
                """;
        String chapterOne = "<html><head><title>First Chapter</title></head><body>"
                + "<h1>First Chapter</h1><p>" + "中".repeat(1200) + "</p>"
                + "<script>malicious()</script></body></html>";
        String chapterTwo = "<html><head><title>Second Chapter</title></head><body>"
                + "<h1>Second Chapter</h1><p>" + "文".repeat(600) + "</p></body></html>";

        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeStored(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII));
            writeEntry(zip, "META-INF/container.xml", container.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/content.opf", opf.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/chapter1.xhtml", chapterOne.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/chapter2.xhtml", chapterTwo.getBytes(StandardCharsets.UTF_8));
            zip.finish();
            return output.toByteArray();
        }
    }

    private void writeStored(ZipOutputStream zip, String name, byte[] content) throws Exception {
        CRC32 crc = new CRC32();
        crc.update(content);
        ZipEntry entry = new ZipEntry(name);
        entry.setMethod(ZipEntry.STORED);
        entry.setSize(content.length);
        entry.setCompressedSize(content.length);
        entry.setCrc(crc.getValue());
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    private void writeEntry(ZipOutputStream zip, String name, byte[] content) throws Exception {
        zip.putNextEntry(new ZipEntry(name));
        zip.write(content);
        zip.closeEntry();
    }
}
