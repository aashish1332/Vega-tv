package tv.vega.tv.player;

import android.net.Uri;
import android.util.Log;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Plays every progressive HTTP video over parallel range requests.
 *
 * <p>Parallel delivery is unconditional: a 90 Mbps remux, a 300 MB episode and
 * a 40 MB short all start on ordered chunks across up to four sockets, and the
 * server's single-connection speed is never a reason to stay serial. A host
 * that shapes one connection can no longer leave the player below the film's
 * bitrate; the host itself decides the aggregate, so the source does not guess
 * it from one socket.
 *
 * <p>The first open still makes one normal request. It is the only way to learn
 * the file's size and whether the server honours byte ranges, and it remains
 * the fallback stream. As soon as that response proves ranges (a 206, or
 * {@code Accept-Ranges: bytes} validated by the first chunk), the source
 * switches at the exact byte the player has reached: nothing is downloaded
 * twice and no data is lost. Later seeks on the same URL skip that request and
 * engage the chunks from the remembered size at once.
 *
 * <p>The single request, the range probe and every fallback use the caller's
 * normal header-aware factory, wrapped in {@link RangeFallbackDataSource} so a
 * server that refuses a large unbounded GET with 403 is retried as bounded
 * ranges. Chunks use a second factory built on an HTTP/1.1-only client:
 * concurrent requests to the same host then occupy separate sockets instead of
 * being multiplexed onto one HTTP/2 connection, which is the whole point of
 * parallel range downloading.
 *
 * <p>Only Media3's progressive pipeline carries the two flags this source
 * requires, so HLS/DASH requests -- playlists, keys and both full and
 * byte-range segments -- and the Matroska cue probes stay on one request:
 * they are not films, and chunking a few-second segment only adds requests.
 * A side-loaded subtitle is loaded by {@code SingleSampleMediaSource}, which
 * sets only {@code FLAG_ALLOW_GZIP}, so it stays on one request too. A 429 or
 * 503 lowers the connection count for that host. A server that ignores a range
 * is marked unsuitable and the open falls back to one request. A 403 on a
 * chunk is not taken as proof that the server refuses parallel playback: the
 * same URL is retried with a 1 MB bounded range, then with only the
 * connections that are still working, then with an open-ended range, then with
 * the shared HTTP/2 client, and finally with one socket. Only when every shape
 * is refused, or the player has been starved for four seconds while the ladder
 * retried, does that URL stay on one bounded stream for the rest of the
 * session; a new video has a new URL and starts parallel again. Query strings
 * are never logged.
 */
public final class ParallelRangeDataSource implements DataSource {
    private static final String TAG = "VegaParallelStream";

    static final int MAX_CONNECTIONS = 4;

    /**
     * Chunk sizing. These values shape the pipeline; they never decide whether
     * a video is parallelised. The first chunk is small so playback starts
     * quickly, then the chunks grow to the cap.
     */
    private static final int FIRST_CHUNK_BYTES = 1024 * 1024;
    private static final int MAX_CHUNK_BYTES = 8 * 1024 * 1024;
    /** Until the player has read this much from an open, only two chunks run. */
    private static final long CONFIRM_PLAYBACK_BYTES = 512L * 1024L;
    private static final int READ_BUFFER_BYTES = 64 * 1024;
    private static final int MAX_CHUNK_ATTEMPTS = 3;
    /**
     * 403s within this window are one burst: several sockets can be refused at
     * the same instant, and each burst gets exactly one new request shape. The
     * retry below waits slightly longer than this, so a sequential retry is a
     * new burst and actually advances the ladder instead of repeating a shape.
     */
    private static final long FORBIDDEN_BURST_MS = 1000L;
    /** Safety net; the request shapes run out before this many bursts. */
    private static final int MAX_FORBIDDEN_BURSTS = 8;
    /** A 403 right after the chunk sockets close clears within this many tries. */
    private static final int MAX_FORBIDDEN_REOPEN_ATTEMPTS = 3;
    /** Initial opens retried when the previous stream's sockets are still counted. */
    private static final int MAX_OPEN_ATTEMPTS = 3;
    /**
     * The 403 request-shape ladder may retry for a while, but the player must
     * not stay dry that long: once it has been starved this long with the
     * ladder still active, one request takes over.
     */
    private static final long FORBIDDEN_STALL_MS = 4000L;
    /** How long the engine may keep draining buffered chunks before the fallback. */
    private static final long DRAIN_TIMEOUT_MS = 4000L;
    /** A drain that stops receiving bytes for this long is a dead socket, not progress. */
    private static final long DRAIN_STALL_MS = 1000L;
    private static final int MAX_REMEMBERED_URLS = 32;
    /** 429s within this time of a cut belong to the same burst and do not cut again. */
    private static final long RATE_LIMIT_BURST_MS = 3000L;
    private static final int MAX_REOPEN_ATTEMPTS = 4;

    /**
     * The two flags Media3's progressive pipeline always sets on its media
     * request ({@code ProgressiveMediaPeriod$ExtractingLoadable} in 1.4.1
     * calls {@code DataSpec.Builder.setFlags(6)}).
     *
     * <p>They are the only reliable way to tell a progressive film from an HLS
     * or DASH request at the DataSource layer. HLS sets 0, 1 or 8 and DASH
     * sets 0 or 8 -- never both of these -- so a full segment, a playlist or a
     * key is excluded whatever its length. Requiring both keeps the chunk
     * engine on real videos without a size floor that would leave small films
     * serial.
     */
    private static final int PROGRESSIVE_FLAGS =
            DataSpec.FLAG_DONT_CACHE_IF_LENGTH_UNKNOWN
                    | DataSpec.FLAG_ALLOW_CACHE_FRAGMENTATION;

    /**
     * Chunk buffers sit on top of the player's own forward buffer, so the
     * window is sized from the heap rather than fixed. Four megabytes per
     * socket keeps all four busy on a low-memory box; eight on a larger one.
     */
    private static final long WINDOW_BYTES = Math.max(
            16L * 1024L * 1024L,
            Math.min(48L * 1024L * 1024L, Runtime.getRuntime().maxMemory() / 8L));
    private static final int CHUNK_CAP_BYTES = (int) Math.max(
            2L * 1024L * 1024L,
            Math.min((long) MAX_CHUNK_BYTES, WINDOW_BYTES / MAX_CONNECTIONS));

    /** Per URL: range support proven, and how parallel requests behaved. */
    private static final Map<String, UrlState> URL_STATES = new ConcurrentHashMap<>();
    /** Per host: connections allowed; lowered by each 429 or 503. */
    private static final Map<String, AtomicInteger> HOST_LIMITS = new ConcurrentHashMap<>();

    private static final ExecutorService WORKERS = Executors.newCachedThreadPool(runnable -> {
        Thread thread = new Thread(runnable, "VegaParallelStream");
        thread.setDaemon(true);
        // A cached pool has no uncaught-exception handler of its own, so an
        // escaping throwable would reach Android's default handler and kill
        // the process. Log it and let the engine fall back instead.
        thread.setUncaughtExceptionHandler((failed, error) ->
                Log.e(TAG, "Uncaught failure on " + failed.getName(), error));
        return thread;
    });

    /** The decision the current media item made, for the Stats overlay. */
    private static volatile String diagnostics = "one connection";

    /**
     * The mode and reason from the most recent playback, e.g.
     * {@code "parallel 4x"} or {@code "single - server ignores ranges"}.
     * Best-effort diagnostics only.
     */
    public static String diagnostics() {
        return diagnostics;
    }

    /**
     * Clears the Stats line for a newly selected media item.
     *
     * <p>Without this the overlay keeps the previous video's decision, so an
     * HLS stream or a retried film can display a stale "fell back from
     * parallel" that belongs to something the user is no longer watching.
     * Called immediately before the player replaces its media item.
     */
    public static void resetDiagnostics() {
        diagnostics = "one connection";
    }

    private static void setDiagnostics(String value) {
        diagnostics = value;
    }

    private static final class UrlState {
        volatile boolean unsuitable;
        /** The server has answered a byte range with a 206 for this file. */
        volatile boolean rangeProven;
        volatile long totalLength = C.LENGTH_UNSET;
        /**
         * Parallel chunks were refused (403) or unusable for this URL. The URL
         * stays on one stream; a different video has a different URL and is
         * not affected.
         */
        volatile boolean parallelRefused;
        /**
         * Sockets this URL accepted after a 403. Learned per URL, not per host:
         * a refusal on one file must not silently serialise every later video
         * on the same CDN.
         */
        volatile int connectionCap = MAX_CONNECTIONS;
        /**
         * Request size a 403 taught this URL to accept. 0 means the full chunk;
         * a value means every chunk is filled by requests of at most this many
         * bytes. Some hosts reject large ranges but serve 1 MB ones.
         */
        volatile int chunkRequestBytes;
        /** A 403 taught this URL that only an open-ended range is accepted. */
        volatile boolean openEndedChunks;
        /** A 403 taught this URL that only the shared HTTP/2 client is accepted. */
        volatile boolean chunkViaSingleFactory;
        /** Generation of the current 403 request shape; stale refusals compare against it. */
        volatile int forbiddenStep;
        /** Index into the 403 shape ladder (0..4), independent of cap changes. */
        volatile int forbiddenShape;
        /** Avoids repeating the same log line on every seek within one file. */
        volatile String lastDecision = "";
    }

    private final DataSource.Factory singleFactory;
    private final DataSource.Factory chunkFactory;
    private final DataSource single;
    private final List<TransferListener> transferListeners = new ArrayList<>();

    @Nullable private DataSpec dataSpec;
    @Nullable private Engine engine;
    private boolean singleOpen;
    private long position;
    /** Exclusive end of the open range, or LENGTH_UNSET. */
    private long endPosition = C.LENGTH_UNSET;
    private long totalLength = C.LENGTH_UNSET;
    /** The first response's headers, kept after the single request is closed. */
    private Map<String, List<String>> responseHeaders = Collections.emptyMap();

    private ParallelRangeDataSource(
            DataSource.Factory singleFactory, DataSource.Factory chunkFactory) {
        this.singleFactory = singleFactory;
        this.chunkFactory = chunkFactory;
        this.single = singleFactory.createDataSource();
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
        transferListeners.add(transferListener);
        single.addTransferListener(transferListener);
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        // Media3 closes before reopening, but a failed open or a caller that
        // abandons a source must not leave a socket or a worker behind.
        if (engine != null || singleOpen) {
            try {
                close();
            } catch (IOException ignored) {
                // The new open replaces this state entirely.
            }
        }
        this.dataSpec = dataSpec;
        position = dataSpec.position;
        endPosition = C.LENGTH_UNSET;
        totalLength = C.LENGTH_UNSET;
        responseHeaders = Collections.emptyMap();

        boolean media = isProgressiveMedia(dataSpec);
        UrlState state = media ? urlState(dataSpec.uri) : null;
        boolean bounded = media && RangeFallbackDataSource.requiresBoundedRanges(dataSpec.uri);
        if (bounded && state != null && state.chunkRequestBytes == 0) {
            // The URL already proved that a 1 MB bounded range works. Start the
            // chunk engine with that exact shape instead of letting its first
            // larger request discover the refusal again.
            state.chunkRequestBytes = (int) RangeFallbackDataSource.CHUNK_SIZE;
        }
        int limit = hostLimit(dataSpec.uri).get();

        // A URL that already proved ranges engages at once, so a seek does not
        // pay for a fresh discovery request. The size is remembered from the
        // previous response; the engine still validates every chunk's 206.
        if (state != null && state.rangeProven && !state.unsuitable
                && !state.parallelRefused && limit > 1 && state.connectionCap > 1
                && state.totalLength > position) {
            long end = dataSpec.length == C.LENGTH_UNSET
                    ? state.totalLength
                    : Math.min(state.totalLength, position + dataSpec.length);
            if (end > position) {
                endPosition = end;
                totalLength = state.totalLength;
                engine = new Engine(dataSpec, position, end, state);
                int used = Math.min(MAX_CONNECTIONS,
                        Math.min(limit, state.connectionCap));
                logDecision(state, "parallel-remembered-" + used + modeSuffix(state),
                        String.format(Locale.US,
                        "Parallel %dx range%s: host=%s total=%.1f GB from=%.1f GB "
                                + "(remembered)",
                        used, modeSuffix(state), host(dataSpec.uri),
                        totalLength / 1e9, position / 1e9));
                setDiagnostics(String.format(Locale.US,
                        "parallel %dx%s - remembered", used, modeSuffix(state)));
                return end - position;
            }
        }

        // One normal request discovers the size and range support, and is the
        // stream playback falls back to. A 403 right after the previous
        // stream's sockets closed is often transient (the server still counts
        // them), so a seek, a quality switch or the next video retries it
        // briefly instead of surfacing a playback error.
        singleOpen = true;
        long length;
        for (int attempt = 1; ; attempt++) {
            try {
                length = single.open(dataSpec);
                break;
            } catch (HttpDataSource.InvalidResponseCodeException e) {
                boolean retryable = e.responseCode == 403
                        || e.responseCode == 429 || e.responseCode == 503;
                if (!retryable || attempt >= MAX_OPEN_ATTEMPTS) {
                    closeSingleQuietly();
                    throw e;
                }
                closeSingleQuietly();
                try {
                    Thread.sleep(1000L << (attempt - 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException();
                }
                singleOpen = true;
            } catch (IOException error) {
                // A failed open must not leave the wrapper's upstream socket
                // behind; the next open replaces this state entirely.
                closeSingleQuietly();
                throw error;
            } catch (RuntimeException error) {
                // Keep unchecked failures from a data source out of ExoPlayer's
                // loading thread; an IOException is a normal playback error.
                closeSingleQuietly();
                throw new IOException("Could not open the stream", error);
            }
        }
        responseHeaders = single.getResponseHeaders();

        if (state != null) {
            length = inspectOpen(state, length);
        }
        if (totalLength > 0) {
            endPosition = dataSpec.length == C.LENGTH_UNSET
                    ? totalLength
                    : Math.min(totalLength, position + dataSpec.length);
        } else if (length != C.LENGTH_UNSET) {
            endPosition = position + length;
        }
        if (length == C.LENGTH_UNSET && totalLength > 0) {
            length = totalLength - position;
        }

        if (state != null) {
            // Parallel is the default. Only the server's own answers keep this
            // open on one request: no range support, a refusal earlier in the
            // session, or a known size that cannot bound the engine. A URL that
            // needs bounded ranges still runs the chunk engine, in 1 MB pieces.
            boolean canParallel = state.rangeProven && !state.unsuitable
                    && !state.parallelRefused && limit > 1
                    && state.connectionCap > 1
                    && endPosition != C.LENGTH_UNSET && endPosition > position;
            if (canParallel) {
                switchToParallel();
            } else if (state.unsuitable) {
                logDecision(state, "single-norange", String.format(Locale.US,
                        "Single: host=%s total=%s (server ignores byte ranges)",
                        host(dataSpec.uri),
                        totalLength > 0
                                ? String.format(Locale.US, "%.1f GB", totalLength / 1e9)
                                : "unknown"));
                setDiagnostics("single - server ignores ranges");
            } else if (state.parallelRefused) {
                logDecision(state, "single-refused", String.format(Locale.US,
                        "Single: host=%s total=%.1f GB (parallel requests refused)",
                        host(dataSpec.uri), totalLength / 1e9));
                setDiagnostics("single - parallel refused");
            } else if (limit <= 1) {
                logDecision(state, "single-host", String.format(Locale.US,
                        "Single: host=%s (server limit is one connection)",
                        host(dataSpec.uri)));
                setDiagnostics("single - host limit");
            } else if (state.connectionCap <= 1) {
                logDecision(state, "single-urlcap", String.format(Locale.US,
                        "Single: host=%s (this URL refused extra connections)",
                        host(dataSpec.uri)));
                setDiagnostics("single - URL connection limit");
            } else if (!state.rangeProven) {
                logDecision(state, "single-unproven", String.format(Locale.US,
                        "Single: host=%s (range support not proven)",
                        host(dataSpec.uri)));
                setDiagnostics("single - range support not proven");
            } else if (bounded) {
                logDecision(state, "single-bounded", String.format(Locale.US,
                        "Single: host=%s (server requires bounded ranges)",
                        host(dataSpec.uri)));
                setDiagnostics("single - bounded ranges");
            } else {
                logDecision(state, "single-unknown", String.format(Locale.US,
                        "Single: host=%s total=%s (size unknown)",
                        host(dataSpec.uri),
                        totalLength > 0
                                ? String.format(Locale.US, "%.1f GB", totalLength / 1e9)
                                : "unknown"));
                setDiagnostics("single - size unknown");
            }
        }
        return length;
    }

    /**
     * True only for the whole-file progressive request Media3 makes for a film.
     * HLS/DASH segments, playlists, keys, subtitles and the Matroska cue probes
     * never carry both progressive flags, so they cannot overwrite the video's
     * mode in the Stats overlay.
     */
    private static boolean isProgressiveMedia(DataSpec dataSpec) {
        if (dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET
                || dataSpec.length != C.LENGTH_UNSET
                || (dataSpec.flags & PROGRESSIVE_FLAGS) != PROGRESSIVE_FLAGS) {
            return false;
        }
        String scheme = dataSpec.uri.getScheme();
        return "http".equalsIgnoreCase(scheme) || "https".equalsIgnoreCase(scheme);
    }

    /** Short suffix describing a learned request shape, for logs and Stats. */
    private static String modeSuffix(UrlState state) {
        StringBuilder suffix = new StringBuilder();
        if (state.chunkViaSingleFactory) {
            suffix.append(" HTTP/2");
        }
        if (state.openEndedChunks) {
            suffix.append(" open-ended");
        } else if (state.chunkRequestBytes > 0) {
            suffix.append(" 1MB ranges");
        }
        return suffix.toString();
    }

    /**
     * Applies the next request shape a 403 taught us to try, in the order most
     * likely to clear the refusal without giving up parallel delivery.
     *
     * <p>The first shape is the 1 MB bounded range the official client probes
     * before it streams a refused URL. A URL that already streams 1 MB ranges
     * retries that shape once first. If the retry is refused too while other
     * requests are still downloading, the cap drops to the number of requests
     * the server just accepted. On a one-connection server that is one, and
     * the refusal clears without spending the player's stall deadline on
     * shapes that cannot help. A transient 403 clears on the 1 MB retry, so a
     * server that would have accepted the full connection count keeps it.
     *
     * <p>The open-ended range, the shared HTTP/2 client and one connection
     * follow as the last resorts before the URL stays single.
     *
     * @param running requests still downloading when this refusal arrived,
     *     not counting the refused request itself
     * @return a short description of the new shape, or null when exhausted
     */
    @Nullable
    private static String advanceForbiddenShape(UrlState state, Uri uri, int running) {
        boolean boundedRequired = RangeFallbackDataSource.requiresBoundedRanges(uri);
        while (state.forbiddenShape < 5) {
            int shape = state.forbiddenShape++;
            // Every change bumps the generation the chunks compare against, so
            // a late refusal from the old shape cannot advance the ladder.
            state.forbiddenStep++;
            if (shape == 0) {
                if (state.chunkRequestBytes == 0) {
                    state.chunkRequestBytes = (int) RangeFallbackDataSource.CHUNK_SIZE;
                    state.openEndedChunks = false;
                    return "1MB ranges";
                }
                // The URL already streams 1 MB ranges (the probe succeeded
                // earlier). Retry that exact shape once before reducing the
                // connection count: a transient 403 then costs one retry
                // instead of the URL's parallel delivery.
                return "1MB ranges (retry)";
            } else if (shape == 1) {
                if (running >= 1 && state.connectionCap > running) {
                    state.connectionCap = running;
                    return running == 1 ? "1 connection" : running + " connections";
                }
            } else if (shape == 2) {
                if (!boundedRequired && !state.openEndedChunks) {
                    state.openEndedChunks = true;
                    state.chunkRequestBytes = 0;
                    return "open-ended ranges";
                }
            } else if (shape == 3) {
                if (!state.chunkViaSingleFactory) {
                    state.chunkViaSingleFactory = true;
                    state.openEndedChunks = false;
                    // Keep a learned 1 MB range shape: a URL can need both
                    // bounded ranges and the HTTP/2 client, and resetting the
                    // size here would re-try the large range that already 403d.
                    return "HTTP/2 chunks";
                }
            } else if (shape == 4) {
                if (state.connectionCap > 1) {
                    state.connectionCap = 1;
                    return "1 connection";
                }
            }
        }
        return null;
    }

    /**
     * Turns the first response into a total size and a range decision.
     *
     * <p>A 206 proves ranges and carries the total. A 200 at position 0 is the
     * normal whole-file response; {@code Accept-Ranges: bytes} is trusted, as
     * the official engine trusts it, and the first chunk checks a real 206
     * again. A one-byte probe at byte 0 settles a server that sends neither
     * header. A 200 at a non-zero position means the server ignored the range
     * (and Media3 has already skipped those bytes), so that URL must stay
     * single.
     *
     * @return the length to report to the caller, corrected when a 206 omitted
     *     {@code Content-Length}
     */
    private long inspectOpen(UrlState state, long length) {
        if (state.unsuitable) {
            return length;
        }
        long[] range = parseContentRange(single.getResponseHeaders());
        if (range != null) {
            if (range[0] != position || range[1] < range[0]) {
                // Media3's HTTP source does not skip on a 206, so a range that
                // starts anywhere else would desynchronise the stream.
                state.unsuitable = true;
                return length;
            }
            state.rangeProven = true;
            if (range[2] > 0) {
                state.totalLength = range[2];
                totalLength = range[2];
            }
            if (length == C.LENGTH_UNSET && range[2] > 0) {
                length = range[2] - position;
            }
            return length;
        }
        // No Content-Range: a 200 carrying the whole body from `position`.
        // Only an unbounded open runs to the end of the file, so only then is
        // position + length the file's total. A bounded open (a clip, an HLS
        // byterange segment) reports just its own length and must not overwrite
        // the remembered total with it.
        boolean wholeFile = dataSpec == null || dataSpec.length == C.LENGTH_UNSET;
        if (wholeFile && length != C.LENGTH_UNSET) {
            totalLength = position + length;
            state.totalLength = totalLength;
        }
        if (position > 0) {
            state.unsuitable = true;
            return length;
        }
        if (state.rangeProven) {
            return length;
        }
        if (hasAcceptRanges(single.getResponseHeaders())) {
            // Trusted like the official engine; the first chunk validates.
            state.rangeProven = true;
            return length;
        }
        if (!wholeFile) {
            // A bounded open of unknown size (a clip whose server sent no
            // length) cannot be bounded for the chunk engine.
            return length;
        }
        // A whole-file open that does not advertise ranges. One byte at the
        // start settles it, whatever the file's size: a server that honours
        // the range answers 206, and one that ignores it costs one response
        // and stays single.
        probeRanges(state);
        return length;
    }

    /**
     * Proves range support with one byte at the start of the file.
     *
     * <p>Starting at byte 0 is deliberate: Media3's HTTP source answers a 200
     * to a non-zero range by reading and discarding every preceding byte inside
     * {@code open()}, so a probe at the current (possibly tens-of-GB) position
     * could download the whole film before returning. From byte 0 that skip is
     * zero, and a range-ignoring server costs one response.
     */
    private void probeRanges(UrlState state) {
        DataSpec spec = dataSpec;
        if (spec == null) {
            return;
        }
        DataSource probe = singleFactory.createDataSource();
        try {
            probe.open(spec.buildUpon().setPosition(0).setLength(1L).build());
            Map<String, List<String>> headers = probe.getResponseHeaders();
            long[] range = parseContentRange(headers);
            if (range != null) {
                if (range[0] != 0 || range[1] < 0) {
                    state.unsuitable = true;
                    return;
                }
                if (range[2] > 0) {
                    state.totalLength = range[2];
                    totalLength = range[2];
                }
                state.rangeProven = true;
                return;
            }
            if (hasAcceptRanges(headers)) {
                // Trusted like the official engine; the first chunk validates.
                state.rangeProven = true;
                return;
            }
            // A 200 with no Accept-Ranges: a one-byte range gets the whole
            // file, so chunks would too.
            state.unsuitable = true;
        } catch (HttpDataSource.InvalidResponseCodeException error) {
            if (error.responseCode == 416 || error.responseCode == 405) {
                state.unsuitable = true;
            }
            // Any other status (429, 503, a transient 5xx) must not disable
            // parallel playback for the whole session.
        } catch (IOException error) {
            // A transient probe failure proves nothing either way.
        } catch (RuntimeException error) {
            // A source closed under the probe must not disable parallel
            // playback for the whole session, nor escape into open().
            Log.w(TAG, "Range probe failed", error);
        } finally {
            try {
                probe.close();
            } catch (IOException ignored) {
                // The probe result is already decided.
            } catch (RuntimeException error) {
                Log.w(TAG, "Closing the range probe failed", error);
            }
        }
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (length == 0) {
            return 0;
        }
        if (engine != null) {
            try {
                int read = engine.read(buffer, offset, length);
                if (read > 0) {
                    position += read;
                }
                return read;
            } catch (FallbackException fallback) {
                fallBackToSingle(fallback.getMessage());
            } catch (RuntimeException error) {
                // A source closed under a blocked read, or a defect inside the
                // engine, must never escape as an unchecked exception: on the
                // loading thread it can stop playback outright. Degrade to one
                // request and keep the stream running.
                Log.e(TAG, "Parallel read failed; continuing on one connection", error);
                fallBackToSingle("parallel read failed");
            }
        }

        int read;
        try {
            read = single.read(buffer, offset, length);
        } catch (RuntimeException error) {
            throw new IOException("Could not read the stream", error);
        }
        if (read > 0) {
            position += read;
        }
        return read;
    }

    /**
     * Drops the chunk engine after a failure and resumes the same open over one
     * normal request.
     *
     * <p>Called from {@link #read}, so the playback position is exactly where
     * the engine stopped and no bytes are repeated. A failed parallel phase
     * must degrade to ordinary streaming rather than stop playback.
     */
    private void fallBackToSingle(@Nullable String reason) throws IOException {
        String detail = shortReason(reason);
        Log.i(TAG, "Back to one connection: " + (detail.isEmpty() ? "unknown" : detail));
        // Publish the reason before the reopen: if the single request also
        // fails, the Stats overlay still names what ended the parallel phase.
        setDiagnostics("single - fell back from parallel"
                + (detail.isEmpty() ? "" : " (" + detail + ")"));
        Engine failed = engine;
        engine = null;
        if (failed != null) {
            failed.close();
        }
        reopenSingle();
    }

    /**
     * Keeps a fallback reason short and free of a query string. The Stats
     * overlay and logcat are read by the user, and a signed URL's query is a
     * credential.
     */
    private static String shortReason(@Nullable String reason) {
        if (reason == null) {
            return "";
        }
        String clean = reason.replace('\n', ' ').replace('\r', ' ').trim();
        int query = clean.indexOf('?');
        if (query >= 0) {
            clean = clean.substring(0, query).trim();
        }
        return clean.length() <= 64 ? clean : clean.substring(0, 64) + "...";
    }

    /** Leaves the single request at the current byte and starts ordered chunks. */
    private void switchToParallel() {
        DataSpec spec = dataSpec;
        if (spec == null || endPosition == C.LENGTH_UNSET) {
            return;
        }
        UrlState state = urlState(spec.uri);
        if (state.unsuitable || state.parallelRefused) {
            return;
        }
        if (state.chunkRequestBytes == 0
                && RangeFallbackDataSource.requiresBoundedRanges(spec.uri)) {
            state.chunkRequestBytes = (int) RangeFallbackDataSource.CHUNK_SIZE;
        }
        closeSingleQuietly();
        engine = new Engine(spec, position, endPosition, state);
        int used = Math.min(MAX_CONNECTIONS,
                Math.min(hostLimit(spec.uri).get(), state.connectionCap));
        logDecision(state, "parallel-" + used + modeSuffix(state), String.format(Locale.US,
                "Parallel %dx range%s: host=%s total=%.1f GB from=%.1f GB",
                used, modeSuffix(state), host(spec.uri),
                totalLength / 1e9, position / 1e9));
        setDiagnostics(String.format(Locale.US,
                "parallel %dx%s", used, modeSuffix(state)));
    }

    /** Continues the open range from the current byte over one normal request. */
    private void reopenSingle() throws IOException {
        DataSpec spec = dataSpec;
        if (spec == null) {
            throw new IOException("Source is not open");
        }
        long length = endPosition == C.LENGTH_UNSET || spec.length == C.LENGTH_UNSET
                ? C.LENGTH_UNSET
                : endPosition - position;
        closeSingleQuietly();
        DataSpec rest = spec.buildUpon().setPosition(position).setLength(length).build();
        for (int attempt = 1; ; attempt++) {
            try {
                singleOpen = true;
                single.open(rest);
                return;
            } catch (HttpDataSource.InvalidResponseCodeException e) {
                // The server may still count the parallel requests for a moment.
                // A 403 here is usually that same burst: the chunk engine has
                // just closed its sockets, and the server needs a beat to
                // release them. Give it the same retry as an explicit rate
                // limit, but a shorter one: a persistent 403 needs a fresh
                // signed URL, which only the player's retry can resolve.
                int limit = e.responseCode == 403
                        ? MAX_FORBIDDEN_REOPEN_ATTEMPTS
                        : MAX_REOPEN_ATTEMPTS;
                if ((e.responseCode != 429 && e.responseCode != 503 && e.responseCode != 403)
                        || attempt >= limit) {
                    closeSingleQuietly();
                    throw e;
                }
                closeSingleQuietly();
                try {
                    Thread.sleep(1000L << (attempt - 1));
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new java.io.InterruptedIOException();
                }
            } catch (RuntimeException error) {
                closeSingleQuietly();
                throw new IOException("Could not reopen the stream", error);
            }
        }
    }

    @Override
    @Nullable
    public Uri getUri() {
        return dataSpec == null ? null : dataSpec.uri;
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return responseHeaders;
    }

    @Override
    public void close() throws IOException {
        Engine current = engine;
        engine = null;
        if (current != null) {
            current.close();
        }
        dataSpec = null;
        responseHeaders = Collections.emptyMap();
        if (singleOpen) {
            singleOpen = false;
            try {
                single.close();
            } catch (RuntimeException error) {
                throw new IOException("Could not close the stream", error);
            }
        }
    }

    private void closeSingleQuietly() {
        if (!singleOpen) {
            return;
        }
        singleOpen = false;
        try {
            single.close();
        } catch (IOException ignored) {
            // The replacement request reports its own errors.
        } catch (RuntimeException error) {
            Log.w(TAG, "Closing the single request failed", error);
        }
    }

    private static UrlState urlState(Uri uri) {
        if (URL_STATES.size() > MAX_REMEMBERED_URLS) {
            URL_STATES.clear();
        }
        String key = uri.toString();
        UrlState state = URL_STATES.get(key);
        if (state == null) {
            UrlState created = new UrlState();
            UrlState existing = URL_STATES.putIfAbsent(key, created);
            state = existing == null ? created : existing;
        }
        return state;
    }

    private static AtomicInteger hostLimit(Uri uri) {
        String host = uri.getHost() == null ? "" : uri.getHost();
        AtomicInteger limit = HOST_LIMITS.get(host);
        if (limit == null) {
            AtomicInteger created = new AtomicInteger(MAX_CONNECTIONS);
            AtomicInteger existing = HOST_LIMITS.putIfAbsent(host, created);
            limit = existing == null ? created : existing;
        }
        return limit;
    }

    private static String host(Uri uri) {
        String host = uri.getHost();
        return host == null || host.isEmpty() ? "unknown" : host;
    }

    private static void logDecision(UrlState state, String key, String message) {
        if (key.equals(state.lastDecision)) {
            return;
        }
        state.lastDecision = key;
        Log.i(TAG, message);
    }

    /**
     * Lowers a host's connection limit to the number of requests still working, never below
     * {@code floor}. Written as a CAS loop because {@code AtomicInteger.updateAndGet} only exists
     * from Android 8 (API 24) and this app supports API 21.
     */
    private static int lowerHostLimit(AtomicInteger limit, int floor, int working) {
        while (true) {
            int value = limit.get();
            int next = Math.max(Math.min(floor, value), Math.min(value - 1, working));
            if (value == next || limit.compareAndSet(value, next)) {
                return next;
            }
        }
    }

    /** Returns [first, last, total] from a Content-Range header, or null. */
    @Nullable
    private static long[] parseContentRange(Map<String, List<String>> headers) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() == null
                    || !entry.getKey().equalsIgnoreCase("Content-Range")
                    || entry.getValue().isEmpty()) {
                continue;
            }
            String value = entry.getValue().get(0).trim().toLowerCase(Locale.US);
            if (!value.startsWith("bytes ")) {
                return null;
            }
            try {
                String[] rangeAndTotal = value.substring(6).split("/");
                String[] firstAndLast = rangeAndTotal[0].split("-");
                long first = Long.parseLong(firstAndLast[0].trim());
                long last = Long.parseLong(firstAndLast[1].trim());
                // Some servers answer a one-byte probe with "bytes 0-0/*".
                boolean knownTotal = rangeAndTotal.length > 1
                        && !rangeAndTotal[1].trim().equals("*");
                long total = knownTotal
                        ? Long.parseLong(rangeAndTotal[1].trim())
                        : C.LENGTH_UNSET;
                if (first < 0 || last < first) {
                    return null;
                }
                return new long[] {first, last, total};
            } catch (RuntimeException malformed) {
                return null;
            }
        }
        return null;
    }

    private static boolean hasAcceptRanges(Map<String, List<String>> headers) {
        for (Map.Entry<String, List<String>> entry : headers.entrySet()) {
            if (entry.getKey() != null
                    && entry.getKey().equalsIgnoreCase("Accept-Ranges")
                    && !entry.getValue().isEmpty()
                    && entry.getValue().get(0).trim().equalsIgnoreCase("bytes")) {
                return true;
            }
        }
        return false;
    }

    /** Thrown by the engine when the read should continue over one normal request. */
    private static final class FallbackException extends IOException {
        FallbackException(String message) {
            super(message);
        }
    }

    private static final class Chunk {
        final long start;
        final byte[] data;
        /** Bytes received, from the chunk start. Guarded by the engine lock. */
        int filled;
        boolean running;
        int attempts;
        long notBefore;
        /**
         * The 403 shape this chunk's current request was made with. A refusal
         * from an older shape must not advance the ladder: the new shape has
         * not actually been tried yet. Guarded by the engine lock.
         */
        int requestStep;

        Chunk(long start, int length) {
            this.start = start;
            this.data = new byte[length];
        }

        long end() {
            return start + data.length;
        }
    }

    /**
     * One chunk request owned by the engine. The worker that created it and
     * {@link Engine#close()} may both close it, and the CAS makes sure the
     * underlying source is closed exactly once even when they race.
     */
    private static final class ManagedSource {
        final DataSource source;
        private final AtomicBoolean closed = new AtomicBoolean();

        ManagedSource(DataSource source) {
            this.source = source;
        }

        boolean isClosed() {
            return closed.get();
        }

        void closeQuietly() {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            try {
                source.close();
            } catch (IOException ignored) {
                // Every worker reports its own result.
            } catch (RuntimeException error) {
                Log.w(TAG, "Closing a chunk request failed", error);
            }
        }
    }

    /** Downloads the chunks just ahead of the player and hands their bytes over in order. */
    private final class Engine {
        private final Object lock = new Object();
        private final DataSpec spec;
        private final long end;
        private final UrlState state;
        private final AtomicInteger hostLimit;
        private final ArrayDeque<Chunk> chunks = new ArrayDeque<>();
        private final Set<ManagedSource> activeSources =
                Collections.newSetFromMap(new ConcurrentHashMap<ManagedSource, Boolean>());

        private long readPosition;
        private long nextChunkStart;
        private int nextChunkBytes = Math.min(FIRST_CHUNK_BYTES, CHUNK_CAP_BYTES);
        private long consumed;
        /**
         * The head chunk has received bytes, so the URL's first request was
         * accepted. Until then only that one chunk runs: starting a second
         * request in the same instant can make the head lose the only socket
         * a one-connection server allows, and the reader then starves behind a
         * chunk it cannot use while the head retries.
         */
        private boolean primed;
        private long windowBytes;
        private int running;
        private long lastCutAt;
        private int cuts;
        private long lastForbiddenAt;
        private int forbiddenBursts;
        /** When the active 403 ladder first refused a request, 0 when none. */
        private long firstForbiddenAt;
        /** One same-shape retry is allowed after every shape has been refused. */
        private boolean forbiddenRetryDone;
        /** When the reader last found no bytes ready, 0 while it is being fed. */
        private long starveAt;
        private long fallbackAt;
        private Chunk drainChunk;
        private long drainFilled;
        private long drainProgressAt;
        private boolean closed;
        @Nullable private String fallbackReason;

        Engine(DataSpec spec, long start, long end, UrlState state) {
            this.spec = spec;
            this.end = end;
            this.state = state;
            this.hostLimit = hostLimit(spec.uri);
            this.readPosition = start;
            this.nextChunkStart = start;
            synchronized (lock) {
                schedule();
            }
        }

        int read(byte[] buffer, int offset, int length) throws IOException {
            synchronized (lock) {
                while (true) {
                    if (closed) {
                        throw new IOException("Source closed");
                    }
                    if (readPosition >= end) {
                        return C.RESULT_END_OF_INPUT;
                    }
                    Chunk head = chunks.peekFirst();
                    if (head != null) {
                        int offsetInChunk = (int) (readPosition - head.start);
                        if (offsetInChunk < 0 || offsetInChunk > head.filled) {
                            // The bookkeeping and the buffered bytes disagree;
                            // continuing would throw out of read() or return
                            // the wrong part of the film. Fall back instead.
                            throw new FallbackException("invalid chunk position");
                        }
                        int available = head.filled - offsetInChunk;
                        if (available > 0) {
                            int count = Math.min(length, available);
                            System.arraycopy(head.data, offsetInChunk, buffer, offset, count);
                            readPosition += count;
                            consumed += count;
                            starveAt = 0;
                            if (readPosition >= head.end()) {
                                chunks.pollFirst();
                                windowBytes -= head.data.length;
                            }
                            schedule();
                            return count;
                        }
                    }
                    if (fallbackReason != null) {
                        // The chunks already downloaded are valid. Drain them
                        // before reopening one stream so a failure does not
                        // throw away the player's buffer. A worker that is
                        // still making progress gets a bounded grace period;
                        // one stuck on a dead socket stops the drain at once
                        // instead of stalling playback for the full timeout.
                        long now = System.currentTimeMillis();
                        if (head == null) {
                            throw new FallbackException(fallbackReason);
                        }
                        if (drainChunk != head) {
                            // A new head starts its own progress window: the
                            // previous chunk's byte count says nothing about
                            // this one, and comparing them would call an
                            // actively downloading chunk stalled.
                            drainChunk = head;
                            drainFilled = head.filled;
                            drainProgressAt = now;
                            if (fallbackAt == 0) {
                                fallbackAt = now;
                            }
                        } else if (head.filled > drainFilled) {
                            drainFilled = head.filled;
                            drainProgressAt = now;
                        }
                        if (!head.running) {
                            throw new FallbackException(fallbackReason);
                        }
                        if (now - drainProgressAt >= DRAIN_STALL_MS
                                || now - fallbackAt >= DRAIN_TIMEOUT_MS) {
                            throw new FallbackException(fallbackReason);
                        }
                    } else {
                        long now = System.currentTimeMillis();
                        if (firstForbiddenAt != 0) {
                            if (starveAt == 0) {
                                starveAt = now;
                            } else if (now - starveAt >= FORBIDDEN_STALL_MS) {
                                // The ladder is still trying request shapes,
                                // but the player has run dry. Keeping playback
                                // moving matters more than proving parallel:
                                // one request takes over. This URL has now
                                // failed to feed the player for four seconds,
                                // so it stays single for the rest of the
                                // session; re-entering the same stall on every
                                // seek or quality change is worse than losing
                                // a parallel phase the server refuses. A new
                                // video has a new URL and starts parallel again.
                                state.parallelRefused = true;
                                fallbackReason = "HTTP 403";
                                lock.notifyAll();
                            }
                        } else {
                            starveAt = 0;
                        }
                        schedule();
                    }
                    try {
                        lock.wait(500);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                        throw new java.io.InterruptedIOException();
                    }
                }
            }
        }

        void close() {
            ArrayList<ManagedSource> toClose;
            synchronized (lock) {
                closed = true;
                chunks.clear();
                windowBytes = 0;
                toClose = new ArrayList<>(activeSources);
                activeSources.clear();
                lock.notifyAll();
            }
            for (ManagedSource source : toClose) {
                source.closeQuietly();
            }
        }

        /** Adds chunks up to the window and starts their downloads. Holds the lock. */
        private void schedule() {
            if (closed || fallbackReason != null) {
                return;
            }
            int connections = connections();
            int window = window(connections);
            while (chunks.size() < window && nextChunkStart < end) {
                int size = (int) Math.min((long) nextChunkBytes, end - nextChunkStart);
                if (windowBytes + size > WINDOW_BYTES && !chunks.isEmpty()) {
                    break;
                }
                chunks.addLast(new Chunk(nextChunkStart, size));
                windowBytes += size;
                nextChunkStart += size;
                if (nextChunkBytes < CHUNK_CAP_BYTES) {
                    nextChunkBytes = (int) Math.min(
                            (long) CHUNK_CAP_BYTES, (long) nextChunkBytes * 2L);
                }
            }
            long now = System.currentTimeMillis();
            for (Chunk chunk : chunks) {
                if (running >= connections) {
                    break;
                }
                if (!chunk.running && chunk.filled < chunk.data.length && now >= chunk.notBefore) {
                    chunk.running = true;
                    running++;
                    WORKERS.execute(() -> runChunk(chunk));
                }
            }
        }

        /**
         * Runs one chunk download and keeps any escaping failure off the
         * process.
         *
         * <p>The worker pool is a plain cached pool, so an unchecked exception
         * on one of its threads would reach Android's default handler and kill
         * the app. {@link #download} already turns source failures into a
         * fallback; this is the last line of defence for anything thrown by
         * the bookkeeping around it.
         */
        private void runChunk(Chunk chunk) {
            try {
                download(chunk);
            } catch (Throwable error) {
                Log.e(TAG, "Chunk worker failed", error);
                synchronized (lock) {
                    if (!closed && fallbackReason == null) {
                        fallbackReason = "chunk worker failed";
                    }
                    lock.notifyAll();
                }
            }
        }

        private int connections() {
            int limit = Math.min(MAX_CONNECTIONS,
                    Math.min(hostLimit.get(), state.connectionCap));
            int byWindow = (int) Math.max(1L, WINDOW_BYTES / CHUNK_CAP_BYTES);
            return Math.max(1, Math.min(limit, byWindow));
        }

        private int window(int connections) {
            if (!primed) {
                // The first request must own the connection on a server that
                // allows only one. Starting a second chunk in the same instant
                // can make the head lose that race; the reader then starves
                // behind a chunk it cannot use while the head retries. One
                // request proves the URL first; the ramp starts as soon as the
                // head receives its first bytes.
                return 1;
            }
            int base = consumed >= CONFIRM_PLAYBACK_BYTES
                    ? connections * 2
                    : Math.min(2, connections);
            return Math.max(1, base);
        }

        /**
         * Fetches one chunk. A server may answer with a shorter range than
         * asked for (some cap range responses), so one chunk can take several
         * requests; each continues exactly where the previous one stopped.
         */
        private void download(Chunk chunk) {
            IOException error = null;
            byte[] buffer = new byte[READ_BUFFER_BYTES];
            try {
                while (true) {
                    long from;
                    long requestLength;
                    boolean viaSingle;
                    synchronized (lock) {
                        if (closed) {
                            return;
                        }
                        from = chunk.start + chunk.filled;
                        if (from >= chunk.end()) {
                            return;
                        }
                        // The shape can change while this chunk is in flight: a
                        // 403 on another socket may have taught the URL that
                        // only 1 MB ranges, an open-ended range or the shared
                        // HTTP/2 client are accepted. Read the whole shape and
                        // the step it belongs to together, so a refusal from
                        // an older shape is recognised as stale and cannot
                        // advance the ladder without the new shape being tried.
                        chunk.requestStep = state.forbiddenStep;
                        viaSingle = state.chunkViaSingleFactory;
                        if (state.openEndedChunks) {
                            requestLength = C.LENGTH_UNSET;
                        } else if (state.chunkRequestBytes > 0) {
                            requestLength = Math.min(
                                    chunk.end() - from, state.chunkRequestBytes);
                        } else {
                            requestLength = chunk.end() - from;
                        }
                    }
                    DataSource source = (viaSingle
                            ? singleFactory : chunkFactory).createDataSource();
                    for (TransferListener listener : transferListeners) {
                        source.addTransferListener(listener);
                    }
                    ManagedSource managed = new ManagedSource(source);
                    boolean added = false;
                    synchronized (lock) {
                        if (!closed) {
                            activeSources.add(managed);
                            added = true;
                        }
                    }
                    if (!added) {
                        managed.closeQuietly();
                        return;
                    }
                    // Engine.close() may have run between the check above and
                    // this point; it closed (or is about to close) this source.
                    if (managed.isClosed()) {
                        return;
                    }
                    try {
                        source.open(spec.buildUpon()
                                .setPosition(from)
                                .setLength(requestLength)
                                .build());
                        if (managed.isClosed()) {
                            return;
                        }
                        long[] range = parseContentRange(source.getResponseHeaders());
                        if (range == null) {
                            // A 200 here is definitive: the server sent the
                            // whole file for a byte range. Media3 may already
                            // have skipped `from` bytes, so never chunk again.
                            state.unsuitable = true;
                            fail("server ignored the byte range");
                            return;
                        }
                        if (range[0] != from || range[1] < from) {
                            fail("server returned an unexpected range");
                            return;
                        }
                        if (range[2] > 0 && state.totalLength > 0
                                && range[2] != state.totalLength) {
                            fail("file size changed");
                            return;
                        }
                        synchronized (lock) {
                            if (firstForbiddenAt != 0 && chunks.peekFirst() == chunk) {
                                // The head request now succeeds with the
                                // learned shape, so the ladder is over for
                                // this stall and a slow read is not a 403.
                                firstForbiddenAt = 0;
                                starveAt = 0;
                            }
                        }
                        long toRead = Math.min(chunk.end(), range[1] + 1L) - from;
                        readBody(source, chunk, buffer, toRead);
                        synchronized (lock) {
                            if (closed) {
                                return;
                            }
                            if (chunk.filled >= chunk.data.length) {
                                return;
                            }
                        }
                        // The server capped the range. Request the rest from
                        // the next byte; this is a normal short 206, not an
                        // error, so no attempt is counted.
                    } finally {
                        activeSources.remove(managed);
                        managed.closeQuietly();
                    }
                }
            } catch (IOException e) {
                error = e;
            } catch (RuntimeException e) {
                // Closing a source under a blocked read (Engine.close, a
                // quality or server switch, a fallback) makes OkHttp/Okio
                // throw unchecked "closed" exceptions. On a worker thread
                // those would kill the process; treat them as a failed chunk.
                error = new IOException("Chunk download failed", e);
            } finally {
                synchronized (lock) {
                    chunk.running = false;
                    running--;
                    if (error != null) {
                        onChunkError(chunk, error);
                    }
                    schedule();
                    lock.notifyAll();
                }
            }
        }

        /** Reads exactly {@code toRead} bytes of this response into the chunk. */
        private void readBody(DataSource source, Chunk chunk, byte[] buffer, long toRead)
                throws IOException {
            long readTotal = 0;
            while (readTotal < toRead) {
                int want = (int) Math.min((long) buffer.length, toRead - readTotal);
                int read = source.read(buffer, 0, want);
                if (read == C.RESULT_END_OF_INPUT) {
                    break;
                }
                if (read <= 0) {
                    throw new IOException("No data from the range");
                }
                synchronized (lock) {
                    if (closed) {
                        return;
                    }
                    int space = chunk.data.length - chunk.filled;
                    if (read > space) {
                        // A source that returns more than it was asked for
                        // must not overflow the chunk buffer.
                        throw new IOException("Range delivered more than requested");
                    }
                    System.arraycopy(buffer, 0, chunk.data, chunk.filled, read);
                    chunk.filled += read;
                    if (!primed && chunk == chunks.peekFirst()) {
                        // The head request was accepted and is delivering.
                        // Let the rest of the window start now; before this
                        // point a second request could take the only socket
                        // the server allows and starve the head.
                        primed = true;
                        schedule();
                    }
                    lock.notifyAll();
                }
                readTotal += read;
            }
            if (readTotal < toRead) {
                synchronized (lock) {
                    if (closed) {
                        return;
                    }
                }
                throw new IOException("Range ended early");
            }
        }

        /** Holds the lock. */
        private void onChunkError(Chunk chunk, IOException error) {
            if (closed || fallbackReason != null) {
                return;
            }
            int status = error instanceof HttpDataSource.InvalidResponseCodeException
                    ? ((HttpDataSource.InvalidResponseCodeException) error).responseCode
                    : 0;
            long now = System.currentTimeMillis();
            if (status == 429 || status == 503) {
                // The server limits connections. Keep only as many as are
                // working now, for this host from now on. Several requests can
                // be refused at once; that is one cut.
                if (now - lastCutAt >= RATE_LIMIT_BURST_MS) {
                    lastCutAt = now;
                    // Right after the switch the server may still count the
                    // single request that was just closed, so the first cut
                    // keeps every request still working, never fewer than two.
                    int floor = cuts++ == 0 ? 2 : 1;
                    int working = Math.max(1, running);
                    int limit = lowerHostLimit(hostLimit, floor, working);
                    Log.i(TAG, "Server answered " + status
                            + "; connection limit now " + limit);
                    if (limit <= 1) {
                        fail("server limits connections");
                        return;
                    }
                }
                // A refused request is not a failure of the chunk; wait and retry.
                chunk.notBefore = now + 1000L * Math.min(8, 1 << Math.min(3, chunk.attempts));
                chunk.attempts = Math.min(chunk.attempts + 1, MAX_CHUNK_ATTEMPTS - 1);
                return;
            } else if (status == 403) {
                // A 403 is not proof that the server refuses parallel playback:
                // it can be the single request that was just closed still
                // counting against a connection limit, a large range, an
                // open-ended range, or the HTTP/1.1 client. Retry the same URL
                // with one new shape per burst, and only keep it single when
                // every shape has been refused.
                //
                // A request made with an older shape can fail after the ladder
                // has already moved on. Its 403 says nothing about the new
                // shape, so it must not advance the ladder or exhaust it; it
                // simply retries with the shape that is current now.
                boolean currentShape = chunk.requestStep == state.forbiddenStep;
                if (currentShape && firstForbiddenAt == 0) {
                    firstForbiddenAt = now;
                }
                if (currentShape && now - lastForbiddenAt >= FORBIDDEN_BURST_MS) {
                    lastForbiddenAt = now;
                    forbiddenBursts++;
                    String shape = advanceForbiddenShape(state, spec.uri, running);
                    if (shape == null) {
                        // Every shape has now been refused. One last refusal is
                        // often the previous stream's sockets still counting,
                        // so retry the final shape once before giving up on
                        // parallel for this URL; the next open can still learn
                        // from a different shape.
                        if (!forbiddenRetryDone) {
                            forbiddenRetryDone = true;
                            Log.i(TAG, "Server answered 403; retrying the last shape once");
                        } else {
                            state.parallelRefused = true;
                            Log.i(TAG, "Server answered 403; every request shape was refused");
                            fail("HTTP 403");
                            return;
                        }
                    } else if (forbiddenBursts > MAX_FORBIDDEN_BURSTS) {
                        state.parallelRefused = true;
                        Log.i(TAG, "Server answered 403; too many request shapes");
                        fail("HTTP 403");
                        return;
                    } else {
                        Log.i(TAG, "Server answered 403 at byte " + (chunk.start + chunk.filled)
                                + "; retrying as " + shape);
                        setDiagnostics(String.format(Locale.US,
                                "parallel %dx%s", connections(), modeSuffix(state)));
                    }
                }
                // The refused request is not a failed chunk: the same chunk
                // continues with the current shape after the burst has cleared.
                // Waiting just past the burst window makes the next refusal a
                // new burst, so one shape is tried per retry, not one per two.
                chunk.attempts = Math.min(chunk.attempts + 1, MAX_CHUNK_ATTEMPTS - 1);
                chunk.notBefore = now + FORBIDDEN_BURST_MS + 100L;
                return;
            } else if (status >= 400 && status < 500) {
                fail("HTTP " + status);
                return;
            }
            chunk.attempts++;
            if (chunk.attempts >= MAX_CHUNK_ATTEMPTS) {
                fail(error.getMessage() == null ? "repeated errors" : error.getMessage());
                return;
            }
            chunk.notBefore = now + (1000L << Math.min(3, chunk.attempts));
        }

        /** Holds the lock, or takes it. */
        private void fail(String reason) {
            synchronized (lock) {
                if (fallbackReason == null) {
                    fallbackReason = reason;
                }
                lock.notifyAll();
            }
        }
    }

    /** Wraps two factories; each source decides per open whether to use parallel requests. */
    public static final class Factory implements DataSource.Factory {
        private final DataSource.Factory singleFactory;
        private final DataSource.Factory chunkFactory;

        public Factory(
                DataSource.Factory singleFactory,
                DataSource.Factory chunkFactory) {
            this.singleFactory = singleFactory;
            this.chunkFactory = chunkFactory;
        }

        @Override
        public DataSource createDataSource() {
            return new ParallelRangeDataSource(singleFactory, chunkFactory);
        }
    }
}
