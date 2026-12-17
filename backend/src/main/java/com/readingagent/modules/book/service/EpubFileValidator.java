package com.readingagent.modules.book.service;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.config.EpubUploadConfig;
import java.io.BufferedInputStream;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.zip.ZipEntry;
import java.util.zip.ZipException;
import java.util.zip.ZipInputStream;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilder;
import javax.xml.parsers.DocumentBuilderFactory;
import javax.xml.parsers.ParserConfigurationException;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.SAXException;
import org.xml.sax.helpers.DefaultHandler;

@Component
public class EpubFileValidator {
    private final long maxFileSize;

    public EpubFileValidator(EpubUploadConfig config) {
        this.maxFileSize = config.maxBytes();
    }

    private static final String EPUB_CONTENT_TYPE = "application/epub+zip";
    private static final byte[] EPUB_MIMETYPE = EPUB_CONTENT_TYPE.getBytes(StandardCharsets.US_ASCII);
    private static final byte[] EPUB_MIMETYPE_CRLF = (EPUB_CONTENT_TYPE + "\r\n").getBytes(StandardCharsets.US_ASCII);
    private static final int MAX_CONTAINER_XML_SIZE = 1024 * 1024;
    private static final int MAX_FILENAME_LENGTH = 255;
    private static final int MAX_PACKAGE_DOCUMENT_SIZE = 1024 * 1024;
    private static final int MAX_AUTHOR_LENGTH = 255;

    public ValidatedEpub validate(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BusinessException("File is required");
        }
        if (file.getSize() > maxFileSize) {
            throw new BusinessException(413, "文件超过服务器上传上限");
        }

        String originalFilename = sanitizeFilename(file.getOriginalFilename());
        if (originalFilename.length() > MAX_FILENAME_LENGTH
                || !originalFilename.toLowerCase(Locale.ROOT).endsWith(".epub")) {
            throw new BusinessException("Only EPUB files are supported");
        }
        String title = originalFilename.substring(0, originalFilename.length() - 5).trim();
        if (title.isEmpty() || title.length() > MAX_FILENAME_LENGTH) {
            throw new BusinessException("EPUB filename must produce a valid title");
        }
        if (!EPUB_CONTENT_TYPE.equals(normalizeContentType(file.getContentType()))) {
            throw new BusinessException("EPUB content type must be application/epub+zip");
        }

        validateZipMagic(file);
        String fileHash = calculateSha256(file);
        String packageDocumentPath = validateEpubStructure(file);
        String author = readAuthor(file, packageDocumentPath);
        return new ValidatedEpub(originalFilename, title, fileHash, file.getSize(), EPUB_CONTENT_TYPE, author);
    }

    private String sanitizeFilename(String originalFilename) {
        if (originalFilename == null || originalFilename.isBlank()) {
            throw new BusinessException("Filename is required");
        }
        String normalized = originalFilename.replace('\\', '/');
        String filename = normalized.substring(normalized.lastIndexOf('/') + 1).trim();
        if (filename.isEmpty() || filename.chars().anyMatch(Character::isISOControl)) {
            throw new BusinessException("Filename is invalid");
        }
        return filename;
    }

    private String normalizeContentType(String contentType) {
        if (contentType == null) {
            return "";
        }
        int parameterStart = contentType.indexOf(';');
        String value = parameterStart >= 0 ? contentType.substring(0, parameterStart) : contentType;
        return value.trim().toLowerCase(Locale.ROOT);
    }

    private void validateZipMagic(MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            byte[] header = input.readNBytes(2);
            if (header.length != 2 || header[0] != 0x50 || header[1] != 0x4B) {
                throw new BusinessException("File is not a valid EPUB archive");
            }
        } catch (IOException exception) {
            throw new BusinessException("Unable to read EPUB file");
        }
    }

    private String calculateSha256(MultipartFile file) {
        try (InputStream input = file.getInputStream()) {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] buffer = new byte[8192];
            int read;
            long bytes=0;
            while ((read = input.read(buffer)) != -1) {
                bytes+=read;
                if (bytes>maxFileSize) throw new BusinessException(413,"文件超过服务器上传上限");
                digest.update(buffer, 0, read);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (IOException exception) {
            throw new BusinessException("Unable to read EPUB file");
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private String validateEpubStructure(MultipartFile file) {
        boolean mimetypeFound = false;
        String packageDocumentPath = null;
        try (ZipInputStream zip = new ZipInputStream(
                new BufferedInputStream(file.getInputStream()))) {
            ZipEntry entry;
            boolean firstEntry = true;
            var policy=new EpubArchivePolicy();
            var resources=new java.util.HashSet<String>();
            byte[] buffer = new byte[8192];
            while ((entry = zip.getNextEntry()) != null) {
                policy.register(entry);
                if (!entry.isDirectory()) resources.add(entry.getName());
                if (firstEntry && !"mimetype".equals(entry.getName())) {
                    throw new BusinessException("EPUB mimetype entry must be first");
                }
                if ("mimetype".equals(entry.getName())) {
                    if (!firstEntry || mimetypeFound || entry.getMethod() != ZipEntry.STORED) {
                        throw new BusinessException("EPUB mimetype entry is invalid");
                    }
                    byte[] mimetype = readLimited(zip, EPUB_MIMETYPE_CRLF.length);
                    policy.consume(mimetype.length,mimetype.length);
                    if (!Arrays.equals(EPUB_MIMETYPE, mimetype) && !Arrays.equals(EPUB_MIMETYPE_CRLF, mimetype)) {
                        throw new BusinessException("EPUB mimetype content is invalid");
                    }
                    mimetypeFound = true;
                } else if ("META-INF/container.xml".equals(entry.getName())) {
                    if (packageDocumentPath != null || (entry.getSize() > MAX_CONTAINER_XML_SIZE)) {
                        throw new BusinessException("EPUB container metadata is invalid");
                    }
                    byte[] metadata=readLimited(zip,MAX_CONTAINER_XML_SIZE);
                    policy.consume(metadata.length,metadata.length);
                    packageDocumentPath = validateContainerXml(metadata);
                } else {
                    // getNextEntry would otherwise inflate skipped resources without a bound.
                    int read;
                    long expanded=0;
                    while ((read = zip.read(buffer)) != -1) {
                        expanded += read;
                        policy.consume(read,expanded);
                    }
                    policy.finish(entry,expanded);
                }
                firstEntry = false;
            }
            if (packageDocumentPath!=null && (!EpubArchivePolicy.safePath(packageDocumentPath)
                    || !resources.contains(packageDocumentPath))) throw new BusinessException("EPUB package document is missing");
        } catch (IllegalArgumentException invalid) {
            throw new BusinessException("EPUB 资源路径或解压大小不符合限制");
        } catch (ZipException exception) {
            throw new BusinessException("File is not a valid EPUB archive");
        } catch (IOException exception) {
            throw new BusinessException("Unable to read EPUB file");
        }
        if (!mimetypeFound || packageDocumentPath == null) {
            throw new BusinessException("File is not a valid EPUB archive");
        }
        return packageDocumentPath;
    }

    /**
     * Best-effort: reads {@code dc:creator} from the package document. Missing or malformed
     * metadata yields {@code null} and never rejects an otherwise valid upload.
     */
    private String readAuthor(MultipartFile file, String packageDocumentPath) {
        try (ZipInputStream zip = new ZipInputStream(
                new BufferedInputStream(file.getInputStream()))) {
            ZipEntry entry;
            while ((entry = zip.getNextEntry()) != null) {
                if (packageDocumentPath.equals(entry.getName())) {
                    byte[] content = zip.readNBytes(MAX_PACKAGE_DOCUMENT_SIZE + 1);
                    if (content.length > MAX_PACKAGE_DOCUMENT_SIZE) {
                        return null;
                    }
                    return extractAuthor(content);
                }
            }
        } catch (IOException | RuntimeException exception) {
            return null;
        }
        return null;
    }

    private String extractAuthor(byte[] packageDocument) {
        try {
            var document = newSecureDocumentBuilder().parse(new ByteArrayInputStream(packageDocument));
            NodeList creators = document.getElementsByTagNameNS("*", "creator");
            Set<String> names = new LinkedHashSet<>();
            for (int i = 0; i < creators.getLength(); i++) {
                String name = creators.item(i).getTextContent().strip().replaceAll("\\s+", " ");
                if (!name.isEmpty()) {
                    names.add(name);
                }
            }
            return names.isEmpty() ? null : truncate(String.join(", ", names), MAX_AUTHOR_LENGTH);
        } catch (ParserConfigurationException | SAXException | IOException exception) {
            return null;
        }
    }

    private static String truncate(String value, int maxLength) {
        if (value.length() <= maxLength) {
            return value;
        }
        int end = Character.isHighSurrogate(value.charAt(maxLength - 1)) ? maxLength - 1 : maxLength;
        return value.substring(0, end).strip();
    }

    private byte[] readLimited(InputStream input, int limit) throws IOException {
        byte[] content = input.readNBytes(limit + 1);
        if (content.length > limit) {
            throw new BusinessException("EPUB metadata is too large");
        }
        return content;
    }

    private String validateContainerXml(byte[] content) {
        try {
            var document = newSecureDocumentBuilder().parse(new ByteArrayInputStream(content));
            NodeList rootfiles = document.getElementsByTagNameNS("*", "rootfile");
            for (int i = 0; i < rootfiles.getLength(); i++) {
                String fullPath = ((Element) rootfiles.item(i)).getAttribute("full-path");
                if (!fullPath.isBlank()) {
                    return fullPath;
                }
            }
            throw new BusinessException("EPUB container metadata is invalid");
        } catch (ParserConfigurationException | SAXException | IOException exception) {
            throw new BusinessException("EPUB container metadata is invalid");
        }
    }

    private DocumentBuilder newSecureDocumentBuilder() throws ParserConfigurationException {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        factory.setFeature("http://apache.org/xml/features/nonvalidating/load-external-dtd", false);
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_DTD, "");
        factory.setAttribute(XMLConstants.ACCESS_EXTERNAL_SCHEMA, "");
        factory.setXIncludeAware(false);
        factory.setExpandEntityReferences(false);
        var builder = factory.newDocumentBuilder();
        builder.setErrorHandler(new DefaultHandler());
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new StringReader("")));
        return builder;
    }

    public record ValidatedEpub(
            String originalFilename,
            String title,
            String fileHash,
            long fileSize,
            String contentType,
            String author) {
    }
}
