package com.readingagent.modules.pipeline.parser;

import com.readingagent.config.EpubUploadConfig;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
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
    private final EpubParserService parser = new EpubParserService(new EpubUploadConfig(new MultipartProperties()));

    @Test
    void stopsAtConfiguredUploadLimitBeforeParsing() {
        assertThatThrownBy(() -> parser.parse(new ByteArrayInputStream(new byte[1024 * 1024 + 1])))
                .isInstanceOf(EpubParseException.class).hasMessageContaining("configured upload limit");
    }

    @Test
    void treatsWorkNamedCommentaryAsFrontMatter() {
        assertThat(EpubParserService.isCommentaryTitle("《局外人》的社会现实内涵与人性内涵")).isTrue();
        assertThat(EpubParserService.isCommentaryTitle("关于《局外人》的评论")).isTrue();
        assertThat(EpubParserService.isCommentaryTitle("第十六章 海滩")).isFalse();
        assertThat(EpubParserService.isCommentaryTitle(null)).isFalse();
    }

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
            var layout=chunk.anchor().layout();
            assertThat(layout.end()-layout.start()).isEqualTo(chunk.content().length());
            assertThat(layout.parentEnd()-layout.parentStart()).isBetween(0,2);
            assertThat(chunk.chunkIndex()).isBetween(layout.parentStart(),layout.parentEnd());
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

    @Test
    void splitsOnSentenceBoundariesWhenAvailableAndBuildsContextualEmbeddingText() throws Exception {
        String sentenceA = "莫尔索在炎热的午后走向海滩，阳光刺得他睁不开眼。".repeat(18);
        String sentenceB = "这一刻改变了之后所有的审判与命运。".repeat(18);
        byte[] epub = customEpub(
                "chapter1.xhtml",
                "OEBPS/chapter1.xhtml",
                "<html><body><h1>第一章</h1><p>" + sentenceA + sentenceB + "</p></body></html>");

        List<ParsedChunk> chunks = parser.parse(new ByteArrayInputStream(epub));

        assertThat(chunks).hasSizeGreaterThan(1);
        assertThat(chunks.getFirst().content()).endsWith("。");
        assertThat(chunks.getFirst().embeddingText("局外人"))
                .startsWith("[局外人 | 第一章 | 正文]\n" + chunks.getFirst().content());
        assertThat(chunks.getFirst().embeddingText(null))
                .isEqualTo(chunks.getFirst().content());
    }

    @Test
    void classifiesFrontMatterBodyAndBackMatterSections() throws Exception {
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
                    <item id="preface" href="preface.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch1" href="ch1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="ch2" href="ch2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="afterword" href="afterword.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="preface"/>
                    <itemref idref="ch1"/>
                    <itemref idref="ch2"/>
                    <itemref idref="afterword"/>
                  </spine>
                </package>
                """;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeStored(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII));
            writeEntry(zip, "META-INF/container.xml", container.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/content.opf", opf.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/preface.xhtml",
                    "<html><body><h1>译本序</h1><p>这篇导读剧透了主人公最终被判死刑。</p></body></html>".getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/ch1.xhtml",
                    "<html><body><h1>第一章</h1><p>今天妈妈死了。</p></body></html>".getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/ch2.xhtml",
                    "<html><body><h1>第二章</h1><p>星期天我在阳台看街景。</p></body></html>".getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/afterword.xhtml",
                    "<html><body><h1>译后记</h1><p>关于翻译版本的说明。</p></body></html>".getBytes(StandardCharsets.UTF_8));
            zip.finish();

            List<ParsedChunk> chunks = parser.parse(new ByteArrayInputStream(output.toByteArray()));
            assertThat(chunks).extracting(ParsedChunk::sectionRole).containsExactly(
                    SectionRole.FRONT_MATTER, SectionRole.BODY, SectionRole.BODY, SectionRole.BACK_MATTER);
        }
    }

    @Test
    void prefersEpub3NavTocTitlesAndClassifiesStoreBoilerplate() throws Exception {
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
                    <item id="nav" href="nav.xhtml" media-type="application/xhtml+xml" properties="nav"/>
                    <item id="p0" href="p0.xhtml" media-type="application/xhtml+xml"/>
                    <item id="p1" href="p1.xhtml" media-type="application/xhtml+xml"/>
                    <item id="p2" href="p2.xhtml" media-type="application/xhtml+xml"/>
                    <item id="p3" href="p3.xhtml" media-type="application/xhtml+xml"/>
                  </manifest>
                  <spine>
                    <itemref idref="p0"/>
                    <itemref idref="p1"/>
                    <itemref idref="p2"/>
                    <itemref idref="p3"/>
                  </spine>
                </package>
                """;
        String nav = """
                <html xmlns="http://www.w3.org/1999/xhtml" xmlns:epub="http://www.idpf.org/2007/ops">
                  <body>
                    <nav epub:type="toc">
                      <ol>
                        <li><a href="p1.xhtml#top">プロローグ 月の都</a></li>
                        <li><a href="p2.xhtml">第一章 仮想空間ツクヨミ</a></li>
                      </ol>
                    </nav>
                  </body>
                </html>
                """;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeStored(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII));
            writeEntry(zip, "META-INF/container.xml", container.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/content.opf", opf.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/nav.xhtml", nav.getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/p0.xhtml",
                    "<html><head><title>超かぐや姫！</title></head><body><p>電子書籍 ご利用上の注意 BOOK☆WALKER</p></body></html>".getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/p1.xhtml",
                    "<html><head><title>超かぐや姫！</title></head><body><p>静かな夜に光が差し込んだ。</p></body></html>".getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/p2.xhtml",
                    "<html><head><title>超かぐや姫！</title></head><body><p>彩葉はヘッドセットをつけた。</p></body></html>".getBytes(StandardCharsets.UTF_8));
            writeEntry(zip, "OEBPS/p3.xhtml",
                    "<html><head><title>超かぐや姫！</title></head><body><p>奥付 2026年発行 All rights reserved.</p></body></html>".getBytes(StandardCharsets.UTF_8));
            zip.finish();

            List<ParsedChunk> chunks = parser.parse(new ByteArrayInputStream(output.toByteArray()));
            assertThat(chunks).extracting(ParsedChunk::chapterTitle)
                    .containsExactly("超かぐや姫！", "プロローグ 月の都", "第一章 仮想空間ツクヨミ", "超かぐや姫！");
            assertThat(chunks).extracting(ParsedChunk::sectionRole)
                    .containsExactly(SectionRole.FRONT_MATTER, SectionRole.BODY, SectionRole.BODY, SectionRole.BACK_MATTER);
        }
    }

    @Test
    void splitsNumberedHeadingsInsideCopyrightSpineWithoutLeakingFrontMatter() throws Exception {
        var bytes = customEpub("all.xhtml", "OEBPS/all.xhtml", """
                <html><body><h1>版权信息</h1><p>前言透露结局。</p><p>第 1 章 目录链接</p>
                <h1 id="a">第 1 章 基础</h1><p>正文甲。</p>
                <h1 id="b">第 2 章 应用</h1><p>正文乙。</p>
                <h1 id="c">附录</h1><p>附加内容。</p></body></html>
                """);
        var chunks = parser.parse(new ByteArrayInputStream(bytes));
        assertThat(chunks).extracting(ParsedChunk::sectionRole).containsExactly(
                SectionRole.FRONT_MATTER, SectionRole.BODY, SectionRole.BODY, SectionRole.BACK_MATTER);
        assertThat(chunks).allMatch(c -> c.anchor().spineIndex() == 1);
        assertThat(chunks.get(1).content()).contains("正文甲").doesNotContain("结局", "目录", "正文乙");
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
