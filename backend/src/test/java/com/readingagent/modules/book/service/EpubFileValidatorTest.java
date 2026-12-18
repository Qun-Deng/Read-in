package com.readingagent.modules.book.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.config.EpubUploadConfig;
import org.springframework.boot.autoconfigure.web.servlet.MultipartProperties;
import org.springframework.util.unit.DataSize;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EpubFileValidatorTest {
    private final EpubFileValidator validator = new EpubFileValidator(new EpubUploadConfig(new MultipartProperties()));

    @Test
    void archivePolicyRejectsAmbiguousPathsAndLimitsIndividualInflation() {
        var policy=new EpubArchivePolicy();
        for (var path:new String[]{"/bad","../bad","a/../b","a//b","a\\b","file:abc","x/./a"}) {
            assertThatThrownBy(()->policy.register(new ZipEntry(path))).isInstanceOf(IllegalArgumentException.class);
        }
        policy.register(new ZipEntry("Text/one.xhtml"));
        assertThatThrownBy(()->policy.register(new ZipEntry("Text/one.xhtml"))).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(()->policy.consume(1,64L*1024*1024+1)).isInstanceOf(IllegalArgumentException.class);
        var entry=new ZipEntry("chapter");
        entry.setCompressedSize(2000);
        assertThatThrownBy(()->policy.finish(entry,2L*1024*1024)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void validatesMinimalEpubAndCalculatesContentHash() throws Exception {
        byte[] epub = minimalEpub(false, true);
        var file = new MockMultipartFile(
                "file", "My Book.epub", "application/epub+zip", epub);

        var validated = validator.validate(file);

        assertThat(validated.originalFilename()).isEqualTo("My Book.epub");
        assertThat(validated.title()).isEqualTo("My Book");
        assertThat(validated.fileSize()).isEqualTo(epub.length);
        assertThat(validated.contentType()).isEqualTo("application/epub+zip");
        assertThat(validated.fileHash()).isEqualTo(sha256(epub));
    }

    @Test
    void sanitizesWindowsPathAndContentTypeParameters() throws Exception {
        var file = new MockMultipartFile("file", "C:\\fakepath\\Novel.EPUB",
                "Application/EPUB+Zip; charset=binary", minimalEpub(false, true));

        var validated = validator.validate(file);

        assertThat(validated.originalFilename()).isEqualTo("Novel.EPUB");
        assertThat(validated.title()).isEqualTo("Novel");
    }

    @Test
    void rejectsWrongExtensionOrMimeType() throws Exception {
        byte[] epub = minimalEpub(false, true);

        assertThatThrownBy(() -> validator.validate(
                new MockMultipartFile("file", "book.txt", "application/epub+zip", epub)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("EPUB");
        assertThatThrownBy(() -> validator.validate(
                new MockMultipartFile("file", "book.epub", "application/zip", epub)))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("content type");
    }

    @Test
    void rejectsFakeZipCompressedMimetypeAndMissingContainer() {
        var fakeZip = new MockMultipartFile("file", "fake.epub", "application/epub+zip",
                "not a zip".getBytes(StandardCharsets.UTF_8));
        assertThatThrownBy(() -> validator.validate(fakeZip))
                .isInstanceOf(BusinessException.class);

        assertThatThrownBy(() -> validator.validate(
                new MockMultipartFile("file", "compressed.epub", "application/epub+zip",
                        minimalEpub(true, true))))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("mimetype");

        assertThatThrownBy(() -> validator.validate(
                new MockMultipartFile("file", "missing.epub", "application/epub+zip",
                        minimalEpub(false, false))))
                .isInstanceOf(BusinessException.class);
    }

    @Test
    void rejectsFileAboveConfiguredLimit() {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(DataSize.ofMegabytes(1).toBytes() + 1);

        assertThatThrownBy(() -> validator.validate(file))
                .isInstanceOf(BusinessException.class)
                .satisfies(exception -> assertThat(((BusinessException) exception).getCode()).isEqualTo(413));
    }

    @Test
    void rejectsXmlDoctype() throws Exception {
        String unsafeContainer = """
                <?xml version="1.0"?>
                <!DOCTYPE container [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <container xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="&xxe;" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """;
        var file = new MockMultipartFile("file", "unsafe.epub", "application/epub+zip",
                epubWithContainer(unsafeContainer));

        assertThatThrownBy(() -> validator.validate(file))
                .isInstanceOf(BusinessException.class)
                .hasMessageContaining("container");
    }

    @Test
    void readsAuthorsFromPackageDocument() throws Exception {
        String opf = """
                <?xml version="1.0"?>
                <package xmlns="http://www.idpf.org/2007/opf" version="3.0">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">
                    <dc:title>Ignored Title</dc:title>
                    <dc:creator>  柏瑞尔·马卡姆 </dc:creator>
                    <dc:creator>Second
                      Author</dc:creator>
                    <dc:creator>Second Author</dc:creator>
                    <dc:creator>   </dc:creator>
                  </metadata>
                </package>
                """;
        var file = new MockMultipartFile("file", "Night.epub", "application/epub+zip", epubWithPackage(opf));

        var validated = validator.validate(file);

        assertThat(validated.title()).isEqualTo("Night");
        assertThat(validated.author()).isEqualTo("柏瑞尔·马卡姆, Second Author");
    }

    @Test
    void validatesResourcesAfterFindingTheAuthor() throws Exception {
        byte[] archive = epubWithPackage("<package><creator>Author</creator></package>", false, true);
        var file = new MockMultipartFile("file", "Book.epub", "application/epub+zip", archive);
        assertThatThrownBy(() -> validator.validate(file)).isInstanceOf(BusinessException.class);
    }

    @ParameterizedTest
    @ValueSource(booleans = {true, false})
    void readsOnlyTheDeclaredPackageInEitherEntryOrderWithoutRescanning(boolean packageFirst) throws Exception {
        byte[] archive = epubWithPackage("<package><creator>Author</creator></package>", packageFirst, false);
        var file = new MockMultipartFile("file", "Book.epub", "application/epub+zip", archive) {
            private int opens;

            @Override
            public InputStream getInputStream() throws IOException {
                assertThat(++opens).as("compressed hash and a single ZIP scan").isLessThanOrEqualTo(2);
                return super.getInputStream();
            }
        };
        var validated = validator.validate(file);
        assertThat(validated.author()).isEqualTo("Author");
        assertThat(validated.fileHash()).isEqualTo(sha256(archive));
    }

    @Test
    void truncatesLongAuthorList() throws Exception {
        String creators = "<dc:creator>%s</dc:creator>".formatted("A".repeat(300));
        String opf = """
                <package xmlns="http://www.idpf.org/2007/opf">
                  <metadata xmlns:dc="http://purl.org/dc/elements/1.1/">%s</metadata>
                </package>
                """.formatted(creators);
        var file = new MockMultipartFile("file", "Long.epub", "application/epub+zip", epubWithPackage(opf));

        assertThat(validator.validate(file).author()).hasSize(255);
    }

    @Test
    void acceptsBookWithoutReadableAuthor() throws Exception {
        String missingCreator = "<package><metadata/></package>";
        String malformed = "<package><metadata>";
        String doctype = """
                <?xml version="1.0"?>
                <!DOCTYPE package [<!ENTITY xxe SYSTEM "file:///etc/passwd">]>
                <package xmlns:dc="http://purl.org/dc/elements/1.1/"><dc:creator>&xxe;</dc:creator></package>
                """;
        for (String opf : new String[] {missingCreator, malformed, doctype}) {
            var file = new MockMultipartFile("file", "Book.epub", "application/epub+zip", epubWithPackage(opf));

            var validated = validator.validate(file);

            assertThat(validated.title()).isEqualTo("Book");
            assertThat(validated.author()).isNull();
        }
        var minimal = new MockMultipartFile("file", "Min.epub", "application/epub+zip", minimalEpub(false, true));
        assertThat(validator.validate(minimal).author()).isNull();
    }

    private byte[] epubWithPackage(String opf) throws Exception {
        return epubWithPackage(opf, true, false);
    }

    private byte[] epubWithPackage(String opf, boolean packageFirst, boolean unsafeTail) throws Exception {
        String container = """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeEntry(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII), true);
            writeEntry(zip, "other.opf", "<creator>Other</creator>".getBytes(StandardCharsets.UTF_8), false);
            byte[] metadata = container.getBytes(StandardCharsets.UTF_8);
            if (!packageFirst) writeEntry(zip, "META-INF/container.xml", metadata, false);
            writeEntry(zip, "OEBPS/content.opf", opf.getBytes(StandardCharsets.UTF_8), false);
            if (packageFirst) writeEntry(zip, "META-INF/container.xml", metadata, false);
            if (unsafeTail) writeEntry(zip, "../bad", new byte[0], false);
            zip.finish();
            return output.toByteArray();
        }
    }

    @Test
    void acceptsOnlyExactMimeOrLegacyCrlfAndHonorsLargerLimit() throws Exception {
        var props = new MultipartProperties();
        props.setMaxFileSize(DataSize.ofMegabytes(200));
        var configured = new EpubFileValidator(new EpubUploadConfig(props));
        var file = new MockMultipartFile("file", "large.epub", "application/epub+zip",
                minimalEpub(false, true, "\r\n")) {
            @Override public long getSize() { return 45_341_575L; }
        };
        assertThat(configured.validate(file).fileSize()).isEqualTo(45_341_575L);
        assertThatThrownBy(() -> configured.validate(new MockMultipartFile("file", "bad.epub",
                "application/epub+zip", minimalEpub(false, true, "XY"))))
                .isInstanceOf(BusinessException.class);
    }

    private byte[] minimalEpub(boolean compressMimetype, boolean includeContainer) throws Exception {
        return minimalEpub(compressMimetype, includeContainer, "");
    }

    private byte[] minimalEpub(boolean compressMimetype, boolean includeContainer, String suffix) throws Exception {
        String container = """
                <?xml version="1.0"?>
                <container version="1.0" xmlns="urn:oasis:names:tc:opendocument:xmlns:container">
                  <rootfiles>
                    <rootfile full-path="OEBPS/content.opf" media-type="application/oebps-package+xml"/>
                  </rootfiles>
                </container>
                """;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeEntry(zip, "mimetype", ("application/epub+zip" + suffix).getBytes(StandardCharsets.US_ASCII),
                    !compressMimetype);
            if (includeContainer) {
                writeEntry(zip, "META-INF/container.xml",
                        container.getBytes(StandardCharsets.UTF_8), false);
            }
            writeEntry(zip, "OEBPS/content.opf", "<package/>".getBytes(StandardCharsets.UTF_8), false);
            zip.finish();
            return output.toByteArray();
        }
    }

    private byte[] epubWithContainer(String container) throws Exception {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             ZipOutputStream zip = new ZipOutputStream(output)) {
            writeEntry(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII), true);
            writeEntry(zip, "META-INF/container.xml",
                    container.getBytes(StandardCharsets.UTF_8), false);
            zip.finish();
            return output.toByteArray();
        }
    }

    private void writeEntry(ZipOutputStream zip, String name, byte[] content, boolean stored)
            throws Exception {
        ZipEntry entry = new ZipEntry(name);
        if (stored) {
            CRC32 crc = new CRC32();
            crc.update(content);
            entry.setMethod(ZipEntry.STORED);
            entry.setSize(content.length);
            entry.setCompressedSize(content.length);
            entry.setCrc(crc.getValue());
        }
        zip.putNextEntry(entry);
        zip.write(content);
        zip.closeEntry();
    }

    private String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
