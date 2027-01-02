package com.squareup.zstd.okio;

import com.github.luben.zstd.ZstdInputStream;
import com.github.luben.zstd.ZstdOutputStream;
import java.io.IOException;
import java.lang.reflect.Constructor;
import java.lang.reflect.Method;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;
import okio.Buffer;
import okio.BufferedSink;
import okio.BufferedSource;
import okio.Okio;
import okio.Sink;
import okio.Source;
import okio.Timeout;

/**
 * ABI-compatible override of zstd-kmp-okio's {@code OkioZstd} facade.
 *
 * <p>zstd-kmp only ships 64-bit native binaries ({@code amd64}, {@code aarch64}, {@code x86_64})
 * and lacks {@code /jni/x86/zstd-kmp.dll} on 32-bit Windows x86 (and {@code i386} on Linux).
 * When the platform native resource is missing or fails to initialize, this facade transparently
 * delegates to {@code com.github.luben:zstd-jni} (which bundles {@code win/x86} and {@code linux/i386}).
 */
public final class OkioZstd {
    private static final byte[] emptyByteArray = new byte[0];
    private static final AtomicBoolean kmpBroken = new AtomicBoolean(false);
    public static volatile boolean forceJniFallbackForTest = false;

    private OkioZstd() {}

    public static byte[] getEmptyByteArray() {
        return emptyByteArray;
    }

    public static boolean isZstdKmpNativeAvailable(String osName, String osArch) {
        String os = (osName == null ? "" : osName).toLowerCase(Locale.US);
        String arch = (osArch == null ? "" : osArch).toLowerCase(Locale.US);
        String resource;
        if (os.contains("windows")) {
            resource = "/jni/" + arch + "/zstd-kmp.dll";
        } else if (os.contains("linux")) {
            resource = "/jni/" + arch + "/libzstd-kmp.so";
        } else if (os.contains("mac") || os.contains("darwin")) {
            resource = "/jni/" + arch + "/libzstd-kmp.dylib";
        } else {
            return false;
        }
        return OkioZstd.class.getResource(resource) != null;
    }

    private static boolean shouldUseKmp() {
        if (forceJniFallbackForTest || kmpBroken.get()) {
            return false;
        }
        return isZstdKmpNativeAvailable(
            System.getProperty("os.name", ""),
            System.getProperty("os.arch", "")
        );
    }

    private static final class KmpBridge {
        static final Method ZSTD_COMPRESSOR;
        static final Method ZSTD_DECOMPRESSOR;
        static final Constructor<?> COMPRESS_SINK_CTOR;
        static final Constructor<?> DECOMPRESS_SOURCE_CTOR;

        static {
            try {
                Class<?> zstdCls = Class.forName("com.squareup.zstd.Zstd");
                Class<?> compressorCls = Class.forName("com.squareup.zstd.ZstdCompressor");
                Class<?> decompressorCls = Class.forName("com.squareup.zstd.ZstdDecompressor");
                ZSTD_COMPRESSOR = zstdCls.getMethod("zstdCompressor");
                ZSTD_DECOMPRESSOR = zstdCls.getMethod("zstdDecompressor");
                COMPRESS_SINK_CTOR = Class.forName("com.squareup.zstd.okio.ZstdCompressSink")
                    .getConstructor(BufferedSink.class, compressorCls);
                DECOMPRESS_SOURCE_CTOR = Class.forName("com.squareup.zstd.okio.ZstdDecompressSource")
                    .getConstructor(BufferedSource.class, decompressorCls);
            } catch (ReflectiveOperationException e) {
                throw new ExceptionInInitializerError(e);
            }
        }
    }

    public static Sink zstdCompress(Sink sink) {
        Objects.requireNonNull(sink, "<this>");
        if (shouldUseKmp()) {
            try {
                Object compressor = KmpBridge.ZSTD_COMPRESSOR.invoke(null);
                return (Sink) KmpBridge.COMPRESS_SINK_CTOR.newInstance(Okio.buffer(sink), compressor);
            } catch (ReflectiveOperationException | LinkageError | NullPointerException err) {
                kmpBroken.set(true);
            }
        }
        return zstdCompressWithJni(sink);
    }

    public static Source zstdDecompress(Source source) {
        Objects.requireNonNull(source, "<this>");
        if (shouldUseKmp()) {
            try {
                Object decompressor = KmpBridge.ZSTD_DECOMPRESSOR.invoke(null);
                return (Source) KmpBridge.DECOMPRESS_SOURCE_CTOR.newInstance(Okio.buffer(source), decompressor);
            } catch (ReflectiveOperationException | LinkageError | NullPointerException err) {
                kmpBroken.set(true);
            }
        }
        return zstdDecompressWithJni(source);
    }

    static Sink zstdCompressWithJni(Sink sink) {
        Objects.requireNonNull(sink, "<this>");
        return new JniZstdSink(Okio.buffer(sink));
    }

    static Source zstdDecompressWithJni(Source source) {
        Objects.requireNonNull(source, "<this>");
        return new JniZstdSource(Okio.buffer(source));
    }

    private static final class JniZstdSink implements Sink {
        private final BufferedSink buffered;
        private ZstdOutputStream out;
        private boolean closed;
        private final byte[] scratch = new byte[8192];

        JniZstdSink(BufferedSink buffered) {
            this.buffered = buffered;
        }

        private ZstdOutputStream ensureOut() throws IOException {
            if (out == null) {
                out = new ZstdOutputStream(buffered.outputStream());
            }
            return out;
        }

        @Override
        public void write(Buffer source, long byteCount) throws IOException {
            if (closed) {
                throw new IllegalStateException("closed");
            }
            if (byteCount < 0L) {
                throw new IllegalArgumentException("byteCount < 0: " + byteCount);
            }
            if (byteCount == 0L) {
                return;
            }
            ZstdOutputStream zos = ensureOut();
            long remaining = byteCount;
            while (remaining > 0L) {
                int toRead = (int) Math.min(remaining, scratch.length);
                int read = source.read(scratch, 0, toRead);
                if (read == -1) {
                    throw new IOException("Unexpected end of source buffer");
                }
                zos.write(scratch, 0, read);
                remaining -= read;
            }
        }

        @Override
        public void flush() throws IOException {
            if (closed) {
                throw new IllegalStateException("closed");
            }
            if (out != null) {
                out.flush();
            }
            buffered.flush();
        }

        @Override
        public Timeout timeout() {
            return buffered.timeout();
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException first = null;
            try {
                ZstdOutputStream zos = ensureOut();
                zos.close();
            } catch (IOException e) {
                first = e;
            }
            try {
                buffered.close();
            } catch (IOException e) {
                if (first == null) {
                    first = e;
                }
            }
            if (first != null) {
                throw first;
            }
        }
    }

    private static final class JniZstdSource implements Source {
        private final BufferedSource buffered;
        private ZstdInputStream in;
        private boolean closed;
        private final byte[] scratch = new byte[8192];

        JniZstdSource(BufferedSource buffered) {
            this.buffered = buffered;
        }

        private ZstdInputStream ensureIn() throws IOException {
            if (in == null) {
                ZstdInputStream zis = new ZstdInputStream(buffered.inputStream());
                zis.setContinuous(true);
                in = zis;
            }
            return in;
        }

        @Override
        public long read(Buffer sink, long byteCount) throws IOException {
            if (closed) {
                throw new IllegalStateException("closed");
            }
            if (byteCount < 0L) {
                throw new IllegalArgumentException("byteCount < 0: " + byteCount);
            }
            if (byteCount == 0L) {
                return 0L;
            }
            ZstdInputStream zis = ensureIn();
            int toRead = (int) Math.min(byteCount, scratch.length);
            int n = zis.read(scratch, 0, toRead);
            if (n == -1) {
                return -1L;
            }
            sink.write(scratch, 0, n);
            return n;
        }

        @Override
        public Timeout timeout() {
            return buffered.timeout();
        }

        @Override
        public void close() throws IOException {
            if (closed) {
                return;
            }
            closed = true;
            IOException first = null;
            if (in != null) {
                try {
                    in.close();
                } catch (IOException e) {
                    first = e;
                }
            }
            try {
                buffered.close();
            } catch (IOException e) {
                if (first == null) {
                    first = e;
                }
            }
            if (first != null) {
                throw first;
            }
        }
    }
}
