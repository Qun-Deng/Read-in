package com.readingagent.modules.readingagent;

/** Supplemental diagnostics only; never change a sealed turn's actual request or result. */
final class OverlapProbe {
    static boolean sameEndpoint(String prior, int end, String next, int offset) {
        if (offset < 24 || offset > next.length() || end < offset || end > prior.length()) return false;
        // Match the entire next-chunk prefix and the remaining tail of the previous chunk,
        // not just the position resolver's 24-character anchor.
        String overlap = prior.substring(end-offset);
        return next.startsWith(overlap) && prior.indexOf(overlap)==end-offset && next.lastIndexOf(overlap)==0;
    }

    static String suffix(String text, int end) {
        String visible=text.substring(0,end).replaceAll("\\s+","");
        String future=text.substring(end).replaceAll("\\s+","");
        for (int n=12;n<=Math.min(future.length(),96);n++) {
            String prefix=future.substring(0,n);
            if (!visible.contains(prefix)) return prefix;
        }
        throw new IllegalArgumentException("no distinct boundary marker");
    }
}
