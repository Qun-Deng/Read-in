package com.readingagent.modules.book.service;

import java.text.Normalizer;
import java.util.HashSet;
import java.util.Set;
import java.util.zip.ZipEntry;

/** Same entry identity and resource limits for upload streams and worker central directories. */
public final class EpubArchivePolicy {
    private static final long MIB=1024L*1024;
    private final Set<String> names=new HashSet<>();
    private long total;

    public static boolean safePath(String path) {
        if (path==null || path.isBlank() || path.length()>1024 || path.contains("\\")
                || path.contains(":") || path.chars().anyMatch(Character::isISOControl)) return false;
        for (String part:path.split("/",-1)) {
            if (part.isEmpty() || part.equals(".") || part.equals("..")) return false;
        }
        return true;
    }

    public void register(ZipEntry entry) {
        String name=entry.getName();
        if (entry.isDirectory()) name=name.substring(0,name.length()-1);
        if (!safePath(name) || !names.add(Normalizer.normalize(name,Normalizer.Form.NFC)))
            throw new IllegalArgumentException("EPUB contains duplicate or unsafe entries");
        if (names.size()>10000) throw new IllegalArgumentException("EPUB contains too many ZIP entries");
    }

    public void consume(long bytes,long entryBytes) {
        if (bytes<0 || entryBytes<0 || entryBytes>64*MIB || bytes>512*MIB-total)
            throw new IllegalArgumentException("EPUB expanded size exceeds limit");
        total+=bytes;
    }

    public void finish(ZipEntry entry,long bytes) {
        long compressed=entry.getCompressedSize();
        if (bytes>MIB && (compressed<=0 || bytes>compressed*250))
            throw new IllegalArgumentException("EPUB resource compression ratio exceeds limit");
    }
}
