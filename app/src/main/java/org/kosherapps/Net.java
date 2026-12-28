package org.kosherapps;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Set;

/** Downloads the list and the apps' files, from these places and nowhere else, https only. */
final class Net {
    private static final Set<String> HOSTS = new HashSet<>(Arrays.asList(
            "raw.githubusercontent.com", "github.com", "release-assets.githubusercontent.com", "objects.githubusercontent.com",
            "drive.usercontent.google.com"));      // files that makers give on their own website through Google Drive
    private static final int MOST = 4_000_000;

    static final class Refused extends IOException {
        final int code;

        Refused(int code) {
            super("answer " + code);
            this.code = code;
        }
    }

    interface Progress {
        /** False: stop. */
        boolean at(long done, long all);
    }

    private Net() { }

    static boolean allowed(String address) {
        try {
            return allowed(new URL(address));
        } catch (IOException e) {
            return false;
        }
    }

    private static boolean allowed(URL u) {
        return u.getProtocol().equals("https") && HOSTS.contains(u.getHost()) && u.getPort() == -1 && u.getUserInfo() == null;
    }

    /** Opens an address, following redirects only to the same places. */
    private static HttpURLConnection open(String address, long from, String tag) throws IOException {
        URL url = new URL(address);
        for (int hop = 0; hop < 5; hop++) {
            if (!allowed(url)) throw new IOException("not a place to download from");
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setConnectTimeout(15_000);
            c.setReadTimeout(30_000);
            c.setRequestProperty("User-Agent", "KosherApps/1.0");
            c.setRequestProperty("Accept-Encoding", from >= 0 ? "identity" : "gzip");
            if (from > 0) {
                c.setRequestProperty("Range", "bytes=" + from + "-");
                c.setRequestProperty("If-Range", tag);
            }
            boolean keep = false;
            try {
                int code = c.getResponseCode();
                if (code >= 301 && code <= 308 && code != 304 && c.getHeaderField("Location") != null) {
                    url = new URL(url, c.getHeaderField("Location"));
                    continue;
                }
                if (code != 200 && code != 206) throw new Refused(code);
                keep = true;
                return c;
            } finally {
                if (!keep) c.disconnect();
            }
        }
        throw new IOException("moved too often");
    }

    static byte[] get(String address) throws IOException {
        HttpURLConnection c = open(address, -1, null);
        try (InputStream raw = c.getInputStream();
             InputStream in = "gzip".equals(c.getContentEncoding()) ? new java.util.zip.GZIPInputStream(raw) : raw) {
            ByteArrayOutputStream out = new ByteArrayOutputStream(1 << 18);
            byte[] b = new byte[1 << 14];
            for (int n; (n = in.read(b)) > 0; ) {
                out.write(b, 0, n);
                if (out.size() > MOST) throw new IOException("too long");
            }
            return out.toByteArray();
        } finally {
            c.disconnect();
        }
    }

    /**
     * Downloads a file. When the connection breaks it goes on from where it stopped, up to 6 times in a row
     * without anything new. False: it was stopped.
     */
    static boolean download(String address, File to, Progress progress) throws IOException {
        long done = 0, all = -1;
        String tag = null;
        to.delete();
        for (int failed = 0; ; ) {
            long before = done;
            try {
                HttpURLConnection c = open(address, tag == null ? 0 : done, tag);
                try {
                    boolean more = c.getResponseCode() == 206;
                    if (!more) done = 0;       // from the start: the first time, or the file has changed
                    long rest = Long.parseLong(c.getHeaderField("Content-Length") == null ? "-1" : c.getHeaderField("Content-Length"));
                    all = rest < 0 ? -1 : done + rest;
                    tag = c.getHeaderField("ETag");
                    if (tag != null && tag.startsWith("W/")) tag = null;
                    try (InputStream in = c.getInputStream(); FileOutputStream out = new FileOutputStream(to, more)) {
                        byte[] b = new byte[1 << 16];
                        for (int n; (n = in.read(b)) > 0; ) {
                            out.write(b, 0, n);
                            done += n;
                            if (!progress.at(done, all)) return false;
                        }
                    }
                    if (all < 0 || done == all) return true;
                    throw new IOException("cut short");
                } finally {
                    c.disconnect();
                }
            } catch (Refused e) {
                throw e;
            } catch (IOException e) {
                failed = done > before ? 1 : failed + 1;
                if (failed >= 6 || !progress.at(done, all)) throw e;
                try {
                    Thread.sleep(1000L * failed);
                } catch (InterruptedException i) {
                    return false;
                }
            }
        }
    }
}
