package com.readingagent.modules.pipeline.parser;

import com.readingagent.config.EpubUploadConfig;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;
import javax.xml.XMLConstants;
import javax.xml.parsers.DocumentBuilderFactory;
import org.jsoup.Jsoup;
import org.springframework.stereotype.Component;
import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import org.xml.sax.InputSource;
import org.xml.sax.helpers.DefaultHandler;

@Component
public class EpubParserService {
    private final long maxInputBytes;

    public EpubParserService(EpubUploadConfig config) {
        this.maxInputBytes = config.maxBytes();
    }
    private static final int MAX_CONTAINER_XML_BYTES = 1024 * 1024;
    private static final int MAX_OPF_BYTES = 2 * 1024 * 1024;
    private static final int MAX_CHAPTER_BYTES = 2 * 1024 * 1024;
    private static final int MAX_TOTAL_TEXT_CHARS = 10 * 1024 * 1024;
    private static final int MAX_SPINE_ITEMS = 500;
    private static final Pattern NUMBERED_CHAPTER = Pattern.compile("^第\\s*[一二三四五六七八九十百千万零〇0-9]+\\s*章.*");
    private static final String TEXT_BLOCKS = "h1, h2, h3, h4, p, li, blockquote, pre";
    private static final int CHUNK_SIZE = 500;
    private static final int CHUNK_OVERLAP = 50;
    private static final int MIN_BOUNDARY_OFFSET = 325;
    private static final int EXCERPT_CHARS = 50;
    private static final Pattern WHITESPACE = Pattern.compile("\\s+");
    private static final Pattern EXCESS_NEWLINES = Pattern.compile("\\n{2,}");
    private static final Pattern FRONT_MATTER_TITLE = Pattern.compile(
            "(?i)(^(封面|版权页?|版权声明|版权信息|目录|内容简介|作者简介|出版说明|出版信息|制作说明|编者按|前言|引言|导读|导言|总序|自序|代序|译序|译者序|中文版序|序言|序[一二三四五六七八九十\\d]?|献词|题记|ご利用上の注意|注意書き|はじめに|目次|まえがき|cover|title\\s*page|copyright|contents|table of contents|preface|foreword|introduction|translator'?s? note|notice).*|.*(导读|译者序|译本序|译序|导言|出版说明|版权信息|ご利用上の注意).*)");
    private static final Pattern FRONT_MATTER_HREF = Pattern.compile(
            "(?i)(^|/)(cover|titlepage|copyright|colophon|toc|nav|preface|foreword|intro|introduction|frontmatter|dedication|notice|caution|chui)[^/]*$");
    // Essays/commentary named after the work itself ("《局外人》的社会现实内涵…") are front matter even
    // when a body chapter precedes them in the spine; they routinely discuss the ending.
    private static final Pattern COMMENTARY_TITLE = Pattern.compile("(?i)^(《[^》]{1,100}》|关于《).*");
    private static final Pattern BACK_MATTER_TITLE = Pattern.compile(
            "(?i)(^(后记|译后记|跋|附录|参考文献|注释|年表|大事记|作者年表|致谢|奥付|あとがき|解説|底本|書誌|afterword|postscript|appendix|bibliography|notes|colophon|acknowledg(e)?ments).*|.*(译后记|后记|附录|奥付|あとがき).*)");
    private static final Pattern BACK_MATTER_HREF = Pattern.compile(
            "(?i)(^|/)(afterword|postscript|appendix|bibliography|backmatter|endnotes|colophon|okuduke|atogaki)[^/]*$");
    private static final Pattern BOILERPLATE_TEXT = Pattern.compile(
            "(?i)(ご利用上の注意|BOOK☆WALKER|電子書籍|無断転載|奥付|ISBN[-\\s]*[0-9X]{10,13}|All rights reserved|版权所有|侵权必究)");
    private static final Pattern BODY_CHAPTER_TITLE = Pattern.compile(
            "(?i)^(第[一二三四五六七八九十百千万\\d]+[部卷篇章回节話]|chapter\\s+\\d+|part\\s+[\\divx]+|prologue|epilogue|プロローグ|エピローグ|序章|终章|尾声|进步报告|progress report).*");

    public List<ParsedChunk> parse(InputStream inputStream) {
        Path tempFile = null;
        try {
            tempFile = Files.createTempFile("reading-agent-epub-", ".epub");
            copyBounded(inputStream, tempFile);
            try (ZipFile zip = new ZipFile(tempFile.toFile())) {
                validateEntryCount(zip);
                String opfPath = resolvePackageDocument(zip);
                return parseSpine(zip, opfPath);
            }
        } catch (EpubParseException exception) {
            throw exception;
        } catch (Exception exception) {
            throw new EpubParseException("Unable to parse EPUB", exception);
        } finally {
            if (tempFile != null) {
                try {
                    Files.deleteIfExists(tempFile);
                } catch (IOException ignored) {
                    // Temporary parser files are safe to leave for OS cleanup.
                }
            }
        }
    }

    private void copyBounded(InputStream inputStream, Path tempFile) throws IOException {
        try (InputStream input = inputStream;
             OutputStream output = Files.newOutputStream(tempFile, StandardOpenOption.TRUNCATE_EXISTING)) {
            byte[] buffer = new byte[8192];
            long total = 0;
            int read;
            while ((read = input.read(buffer)) != -1) {
                total += read;
                if (total > maxInputBytes) {
                    throw new EpubParseException("EPUB exceeds the configured upload limit");
                }
                output.write(buffer, 0, read);
            }
        }
    }

    private void validateEntryCount(ZipFile zip) {
        var policy=new com.readingagent.modules.book.service.EpubArchivePolicy();
        Enumeration<? extends ZipEntry> entries = zip.entries();
        while (entries.hasMoreElements()) {
            var entry=entries.nextElement();
            try {
                policy.register(entry);
                policy.consume(entry.getSize(),entry.getSize());
                policy.finish(entry,entry.getSize());
            } catch (IllegalArgumentException invalid) {
                throw new EpubParseException(invalid.getMessage(),invalid);
            }
        }
    }

    private String resolvePackageDocument(ZipFile zip) throws Exception {
        byte[] container = readEntry(zip, "META-INF/container.xml", MAX_CONTAINER_XML_BYTES);
        var document = parseSecureXml(container);
        NodeList rootfiles = document.getElementsByTagNameNS("*", "rootfile");
        for (int i = 0; i < rootfiles.getLength(); i++) {
            String fullPath = ((Element) rootfiles.item(i)).getAttribute("full-path");
            if (!fullPath.isBlank()) {
                return sanitizeZipPath(fullPath);
            }
        }
        throw new EpubParseException("EPUB package document was not found");
    }

    private List<ParsedChunk> parseSpine(ZipFile zip, String opfPath) throws Exception {
        byte[] opf = readEntry(zip, opfPath, MAX_OPF_BYTES);
        var document = parseSecureXml(opf);

        Map<String, ManifestItem> manifest = new HashMap<>();
        String navEntryPath = null;
        String ncxEntryPath = null;
        String opfDirectory = directoryOf(opfPath);
        NodeList items = document.getElementsByTagNameNS("*", "item");
        for (int i = 0; i < items.getLength(); i++) {
            Element item = (Element) items.item(i);
            String id = item.getAttribute("id");
            String href = item.getAttribute("href");
            String mediaType = item.getAttribute("media-type");
            String properties = item.getAttribute("properties");
            manifest.put(id, new ManifestItem(href, mediaType, properties));
            if (navEntryPath == null && hasPropertyToken(properties, "nav") && !href.isBlank()) {
                navEntryPath = resolveRelativePathSafe(opfDirectory, href);
            }
            if (ncxEntryPath == null && "application/x-dtbncx+xml".equalsIgnoreCase(mediaType) && !href.isBlank()) {
                ncxEntryPath = resolveRelativePathSafe(opfDirectory, href);
            }
        }
        if (ncxEntryPath == null) {
            NodeList spines = document.getElementsByTagNameNS("*", "spine");
            if (spines.getLength() > 0) {
                String tocId = ((Element) spines.item(0)).getAttribute("toc");
                ManifestItem tocItem = manifest.get(tocId);
                if (tocItem != null && tocItem.href() != null && !tocItem.href().isBlank()) {
                    ncxEntryPath = resolveRelativePathSafe(opfDirectory, tocItem.href());
                }
            }
        }

        Map<String, String> tocTitles = loadTocTitles(zip, navEntryPath, ncxEntryPath);
        List<SpineSection> sections = new ArrayList<>();
        int totalTextChars = 0;
        long htmlRead=0;
        int spineIndex = 0;
        NodeList itemRefs = document.getElementsByTagNameNS("*", "itemref");
        for (int i = 0; i < itemRefs.getLength(); i++) {
            if (++spineIndex > MAX_SPINE_ITEMS) {
                throw new EpubParseException("EPUB spine exceeds the chapter limit");
            }
            String idRef = ((Element) itemRefs.item(i)).getAttribute("idref");
            ManifestItem item = manifest.get(idRef);
            if (item == null || !isHtml(item.mediaType())) {
                continue;
            }

            String entryPath = resolveRelativePath(opfDirectory, item.href());
            byte[] htmlBytes = readEntry(zip, entryPath, MAX_CHAPTER_BYTES);
            htmlRead+=htmlBytes.length;
            if (htmlRead>64L*1024*1024) throw new EpubParseException("EPUB spine resources exceed the parser limit");
            String html = new String(htmlBytes, StandardCharsets.UTF_8);
            var htmlDocument = Jsoup.parse(html, "", org.jsoup.parser.Parser.htmlParser());
            String epubTypes = collectEpubTypes(htmlDocument);
            htmlDocument.select("script, style, noscript, svg, iframe, object, embed").remove();
            String chapterTitle = chapterTitle(htmlDocument, tocTitles.get(entryPath), spineIndex);
            String text = extractText(htmlDocument);
            if (text.isBlank()) {
                continue;
            }
            totalTextChars += text.length();
            if (totalTextChars > MAX_TOTAL_TEXT_CHARS) {
                throw new EpubParseException("EPUB extracted text exceeds the 10 MB limit");
            }
            var section = new SpineSection(spineIndex, entryPath, chapterTitle, epubTypes, text);
            if (itemRefs.getLength() <= 2 && chapterTitle.startsWith("版权") && epubTypes.isBlank()) {
                sections.addAll(splitPackedBook(section, htmlDocument));
            } else {
                sections.add(section);
            }
        }

        List<ParsedChunk> chunks = new ArrayList<>();
        int globalChunkIndex = 0;
        int totalSections = sections.size();
        boolean bodyStarted = false;
        for (int idx = 0; idx < totalSections; idx++) {
            SpineSection section = sections.get(idx);
            SectionRole role = classifySectionRole(section, idx, totalSections, bodyStarted);
            if (role == SectionRole.BODY) {
                bodyStarted = true;
            }
            var slices = splitWithOverlap(section.text());
            int first = globalChunkIndex;
            int paragraph = 0;
            int cursor = 0;
            for (int child = 0; child < slices.size(); child++) {
                var slice = slices.get(child);
                String chunk = section.text().substring(slice.start(), slice.end());
                while (cursor < slice.start()) if (section.text().charAt(cursor++) == '\n') paragraph++;
                int parent = child / 3 * 3;
                var layout = new SourceAnchor.Layout(section.entryPath(), idx, paragraph, slice.start(), slice.end(),
                        first + parent, first + Math.min(slices.size()-1, parent+2));
                SourceAnchor anchor = new SourceAnchor(section.chapterTitle(), section.spineIndex(),
                        globalChunkIndex, excerpt(chunk), layout);
                chunks.add(new ParsedChunk(globalChunkIndex++, section.chapterTitle(), chunk, anchor, role));
            }
        }
        if (chunks.isEmpty()) {
            throw new EpubParseException("EPUB contains no readable chapters");
        }
        return chunks;
    }

    private byte[] readEntry(ZipFile zip, String path, int maxBytes) throws IOException {
        ZipEntry entry = zip.getEntry(path);
        if (entry == null || entry.isDirectory()) {
            throw new EpubParseException("EPUB entry was not found: " + path);
        }
        try (InputStream input = zip.getInputStream(entry)) {
            byte[] bytes = input.readNBytes(maxBytes + 1);
            if (bytes.length > maxBytes) {
                throw new EpubParseException("EPUB entry exceeds the parser limit: " + path);
            }
            return bytes;
        }
    }

    private org.w3c.dom.Document parseSecureXml(byte[] content) throws Exception {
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
        builder.setEntityResolver((publicId, systemId) -> new InputSource(new ByteArrayInputStream(new byte[0])));
        return builder.parse(new ByteArrayInputStream(content));
    }

    private boolean isHtml(String mediaType) {
        return "application/xhtml+xml".equalsIgnoreCase(mediaType)
                || "text/html".equalsIgnoreCase(mediaType);
    }

    private String chapterTitle(org.jsoup.nodes.Document document, String tocTitle, int spineIndex) {
        String title = tocTitle == null ? "" : normalizeInlineWhitespace(tocTitle);
        if (title.isBlank()) {
            var heading = document.selectFirst("h1, h2, h3, title");
            title = heading == null ? "" : normalizeInlineWhitespace(heading.text());
        }
        if (title.isBlank()) {
            title = "Chapter " + spineIndex;
        }
        return title.length() > 255 ? title.substring(0, 255) : title;
    }

    private Map<String, String> loadTocTitles(ZipFile zip, String navEntryPath, String ncxEntryPath) {
        Map<String, String> titles = new HashMap<>();
        if (navEntryPath != null) {
            parseEpub3NavTitles(zip, navEntryPath, titles);
        }
        if (ncxEntryPath != null) {
            parseEpub2NcxTitles(zip, ncxEntryPath, titles);
        }
        return titles;
    }

    private void parseEpub3NavTitles(ZipFile zip, String navEntryPath, Map<String, String> titles) {
        try {
            byte[] bytes = readEntry(zip, navEntryPath, MAX_OPF_BYTES);
            var navDoc = Jsoup.parse(new String(bytes, StandardCharsets.UTF_8), "", org.jsoup.parser.Parser.htmlParser());
            var tocNav = navDoc.selectFirst("nav[epub|type~=toc], nav[epub\\:type~=toc], nav[role=doc-toc], nav");
            if (tocNav == null) {
                return;
            }
            String navDir = directoryOf(navEntryPath);
            for (var link : tocNav.select("a[href]")) {
                String href = link.attr("href");
                String label = normalizeInlineWhitespace(link.text());
                if (href.isBlank() || label.isBlank()) {
                    continue;
                }
                String resolved = resolveRelativePathSafe(navDir, href);
                if (resolved != null) {
                    titles.putIfAbsent(resolved, label);
                }
            }
        } catch (Exception ignored) {
            // Optional TOC enrichment must never fail EPUB parsing.
        }
    }

    private void parseEpub2NcxTitles(ZipFile zip, String ncxEntryPath, Map<String, String> titles) {
        try {
            byte[] bytes = readEntry(zip, ncxEntryPath, MAX_OPF_BYTES);
            var ncxDoc = parseSecureXml(bytes);
            String ncxDir = directoryOf(ncxEntryPath);
            NodeList navPoints = ncxDoc.getElementsByTagNameNS("*", "navPoint");
            for (int i = 0; i < navPoints.getLength(); i++) {
                Element navPoint = (Element) navPoints.item(i);
                String label = firstDirectChildText(navPoint, "navLabel", "text");
                String src = firstDirectChildAttr(navPoint, "content", "src");
                if (label.isBlank() || src.isBlank()) {
                    continue;
                }
                String resolved = resolveRelativePathSafe(ncxDir, src);
                if (resolved != null) {
                    titles.putIfAbsent(resolved, normalizeInlineWhitespace(label));
                }
            }
        } catch (Exception ignored) {
            // Optional NCX enrichment must never fail EPUB parsing.
        }
    }

    private static String firstDirectChildText(Element parent, String containerLocalName, String leafLocalName) {
        var children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child && containerLocalName.equals(child.getLocalName())) {
                NodeList leaves = child.getElementsByTagNameNS("*", leafLocalName);
                if (leaves.getLength() > 0 && leaves.item(0).getTextContent() != null) {
                    return leaves.item(0).getTextContent().trim();
                }
            }
        }
        return "";
    }

    private static String firstDirectChildAttr(Element parent, String childLocalName, String attrName) {
        var children = parent.getChildNodes();
        for (int i = 0; i < children.getLength(); i++) {
            if (children.item(i) instanceof Element child && childLocalName.equals(child.getLocalName())) {
                String value = child.getAttribute(attrName);
                if (value != null && !value.isBlank()) {
                    return value;
                }
            }
        }
        return "";
    }

    private static boolean hasPropertyToken(String properties, String token) {
        if (properties == null || properties.isBlank()) {
            return false;
        }
        for (String part : properties.trim().split("\\s+")) {
            if (token.equalsIgnoreCase(part)) {
                return true;
            }
        }
        return false;
    }

    private String resolveRelativePathSafe(String baseDirectory, String href) {
        try {
            return resolveRelativePath(baseDirectory, href);
        } catch (EpubParseException ignored) {
            return null;
        }
    }

    // Some books put the copyright page and every chapter in one spine item. Keep
    // the physical spine (and CFI) intact; never treat the preamble as evidence.
    private List<SpineSection> splitPackedBook(SpineSection original, org.jsoup.nodes.Document document) {
        var headings = document.select("h1[id]").stream()
                .filter(h -> NUMBERED_CHAPTER.matcher(normalizeInlineWhitespace(h.text())).matches()).toList();
        if (headings.size() < 2 || headings.size() > MAX_SPINE_ITEMS) return List.of(original);
        var parts = new ArrayList<SpineSection>();
        String title = original.chapterTitle();
        StringBuilder body = new StringBuilder();
        for (var block : document.select(TEXT_BLOCKS)) {
            String line = normalizeInlineWhitespace(block.text());
            if (line.isEmpty()) continue;
            if (block.is("h1") && (headings.contains(block) || BACK_MATTER_TITLE.matcher(line).matches()
                    && parts.size() > 0)) {
                if (!body.isEmpty()) {
                    parts.add(new SpineSection(original.spineIndex(), original.entryPath(), title, "", body.toString()));
                    body.setLength(0);
                }
                title = line.substring(0, Math.min(255, line.length()));
            }
            if (!body.isEmpty()) body.append('\n');
            body.append(line);
        }
        if (!body.isEmpty()) parts.add(new SpineSection(original.spineIndex(), original.entryPath(), title, "", body.toString()));
        return parts;
    }

    private String extractText(org.jsoup.nodes.Document document) {
        var blocks = document.select(TEXT_BLOCKS);
        if (blocks.isEmpty()) {
            return normalizeInlineWhitespace(document.text());
        }
        List<String> lines = new ArrayList<>(blocks.size());
        for (String blockText : blocks.eachText()) {
            String cleaned = normalizeInlineWhitespace(blockText);
            if (!cleaned.isEmpty()) {
                lines.add(cleaned);
            }
        }
        String joined = String.join("\n", lines);
        return EXCESS_NEWLINES.matcher(joined).replaceAll("\n");
    }

    private String normalizeInlineWhitespace(String text) {
        return WHITESPACE.matcher(text.replace('\u00a0', ' ')).replaceAll(" ").trim();
    }

    private record Slice(int start, int end) {}

    private List<Slice> splitWithOverlap(String text) {
        List<Slice> chunks = new ArrayList<>();
        int start = 0;
        while (start < text.length()) {
            int maxEnd = Math.min(start + CHUNK_SIZE, text.length());
            int end = maxEnd < text.length() ? findChunkBoundary(text, start, maxEnd) : maxEnd;
            if (end < text.length() && Character.isHighSurrogate(text.charAt(end - 1))) {
                end--;
            }
            int left = start, right = end;
            while (left < right && text.charAt(left) <= ' ') left++;
            while (right > left && text.charAt(right-1) <= ' ') right--;
            if (left < right) chunks.add(new Slice(left, right));
            if (end >= text.length()) {
                break;
            }
            start = Math.max(start + 1, end - CHUNK_OVERLAP);
            if (Character.isLowSurrogate(text.charAt(start))) start++;
        }
        return chunks;
    }

    private int findChunkBoundary(String text, int start, int maxEnd) {
        int minEnd = Math.min(maxEnd, start + MIN_BOUNDARY_OFFSET);
        for (int i = maxEnd; i > minEnd; i--) {
            if (text.charAt(i - 1) == '\n') {
                return i;
            }
        }
        for (int i = maxEnd; i > minEnd; i--) {
            if (isSentenceTerminator(text.charAt(i - 1))) {
                return i;
            }
        }
        return maxEnd;
    }

    private boolean isSentenceTerminator(char c) {
        return c == '。' || c == '！' || c == '？' || c == '；'
                || c == '.' || c == '!' || c == '?' || c == ';';
    }

    private String collectEpubTypes(org.jsoup.nodes.Document document) {
        var nodes = document.select("[epub|type], [epub\\:type]");
        if (nodes.isEmpty()) {
            return "";
        }
        StringBuilder builder = new StringBuilder();
        for (var node : nodes) {
            String value = node.attr("epub:type");
            if (!value.isBlank()) {
                builder.append(' ').append(value.toLowerCase(java.util.Locale.ROOT));
            }
        }
        return builder.toString();
    }

    static boolean isCommentaryTitle(String title) {
        return title != null && !title.isBlank() && COMMENTARY_TITLE.matcher(title.trim()).matches();
    }

    private SectionRole classifySectionRole(
            SpineSection section, int sectionIndex, int totalSections, boolean bodyStarted) {
        String types = section.epubTypes();
        String title = section.chapterTitle();
        String path = section.entryPath();
        boolean nearStart = !bodyStarted && sectionIndex < Math.max(2, totalSections / 3);
        boolean nearEnd = totalSections >= 3 && sectionIndex >= totalSections - Math.max(2, totalSections / 4);

        boolean hasBoilerplateText = section.text().length() < 600
                && BOILERPLATE_TEXT.matcher(section.text()).find();

        if (types.contains("backmatter") || types.contains("afterword")
                || types.contains("appendix") || types.contains("bibliography")
                || types.contains("colophon")) {
            return SectionRole.BACK_MATTER;
        }
        if (nearEnd && (BACK_MATTER_TITLE.matcher(title).matches()
                || BACK_MATTER_HREF.matcher(path).find()
                || hasBoilerplateText)) {
            return SectionRole.BACK_MATTER;
        }
        if (isCommentaryTitle(title)) {
            return SectionRole.FRONT_MATTER;
        }
        if (!bodyStarted && BODY_CHAPTER_TITLE.matcher(title).matches()) {
            return SectionRole.BODY;
        }
        if (nearStart && (types.contains("frontmatter") || types.contains("preface")
                || types.contains("foreword") || types.contains("introduction")
                || types.contains("cover") || types.contains("toc") || types.contains("titlepage")
                || FRONT_MATTER_TITLE.matcher(title).matches()
                || FRONT_MATTER_HREF.matcher(path).find()
                || hasBoilerplateText)) {
            return SectionRole.FRONT_MATTER;
        }
        return SectionRole.BODY;
    }

    private String excerpt(String content) {
        int end = content.offsetByCodePoints(0, Math.min(EXCERPT_CHARS, content.codePointCount(0, content.length())));
        return content.substring(0, end);
    }

    private String sanitizeZipPath(String path) {
        String normalized = path.replace('\\', '/');
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (normalized.isBlank() || normalized.contains("..")) {
            throw new EpubParseException("EPUB contains an unsafe package path");
        }
        return normalized;
    }

    private String resolveRelativePath(String baseDirectory, String href) {
        if (href == null || href.isBlank()) {
            throw new EpubParseException("EPUB contains an empty chapter path");
        }
        String withoutFragment = stripFragmentAndQuery(href);
        String decoded = decodeUriPath(withoutFragment);
        if (decoded.isBlank() || decoded.startsWith("/") || decoded.startsWith("\\")) {
            throw new EpubParseException("EPUB contains an unsafe chapter path");
        }
        String normalized = java.nio.file.Paths.get(baseDirectory, decoded).normalize()
                .toString().replace('\\', '/');
        if (normalized.isBlank() || normalized.equals("..")
                || normalized.startsWith("../") || normalized.contains("/../") || normalized.startsWith("/")) {
            throw new EpubParseException("EPUB contains an unsafe chapter path");
        }
        return normalized;
    }

    private String stripFragmentAndQuery(String href) {
        int hash = href.indexOf('#');
        String result = hash >= 0 ? href.substring(0, hash) : href;
        int query = result.indexOf('?');
        return query >= 0 ? result.substring(0, query) : result;
    }

    private String decodeUriPath(String path) {
        try {
            return URLDecoder.decode(path.replace("+", "%2B"), StandardCharsets.UTF_8);
        } catch (IllegalArgumentException exception) {
            throw new EpubParseException("EPUB contains an invalid chapter path", exception);
        }
    }

    private String directoryOf(String path) {
        int slash = path.lastIndexOf('/');
        return slash < 0 ? "" : path.substring(0, slash + 1);
    }

    private record ManifestItem(String href, String mediaType, String properties) {
    }

    private record SpineSection(int spineIndex, String entryPath, String chapterTitle, String epubTypes, String text) {
    }
}
