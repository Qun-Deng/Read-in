package com.readingagent.modules.book.service;

import com.readingagent.common.exception.BusinessException;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.zip.CRC32;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.multipart.MultipartFile;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EpubFileValidatorTest {
    private final EpubFileValidator validator = new EpubFileValidator();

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
    void rejectsFileAboveTwentyMegabytes() {
        MultipartFile file = mock(MultipartFile.class);
        when(file.isEmpty()).thenReturn(false);
        when(file.getSize()).thenReturn(EpubFileValidator.MAX_FILE_SIZE + 1);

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

    private byte[] minimalEpub(boolean compressMimetype, boolean includeContainer) throws Exception {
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
            writeEntry(zip, "mimetype", "application/epub+zip".getBytes(StandardCharsets.US_ASCII),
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
