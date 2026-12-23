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
 * Plays every progressive HTTP video over parallel range requests once the
 * server has proven that it serves ranges.
 *
 * <p>Parallel delivery is the default for every film: a 90 Mbps remux, a 300 MB
 * episode and a 40 MB short are all eligible, and a host that shapes one
 * connection can no longer leave the player below the film's bitrate. The
 * source does not guess the aggregate from one socket: the host's own answers
 * decide it.
 *
 * <p>The first open still makes one normal request. It is the only way to learn
 * the file's size and whether the server honours byte ranges, and it keeps
 * feeding the player while the chunk engine proves itself. Once that response
 * proves ranges (a 206, or {@code Accept-Ranges: bytes} validated by the first
 * chunk), the chunk engine downloads a prefix ahead; the single request is
 * closed only when a second range request has also delivered and every byte the
 * player will read next is already buffered, so a refused chunk cannot stop the
 * first picture. The bytes the single request already delivered are skipped,
 * not downloaded twice into the player. A seek on the same URL opens that
 * proven request again before any chunk runs: a seek must never depend on a
 * chunk request the server has not just accepted.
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
 * is marked unsuitable and the open falls back to one request. While the single
 * request is still feeding the player, a 403 on the probe is the server
 * declining an extra request: the probe stops at once and the single continues.
 * After the handoff, a 403 is retried with a 1 MB bounded range, then with only
 * the connections that are still working, then with an open-ended range, then
 * with the shared HTTP/2 client, and finally with one socket -- unless the
 * buffer ahead is too thin, in which case one request takes over immediately.
 * Only when every shape is refused, or the player has been starved while the
 * ladder retried, does that URL stay on one bounded stream for the rest of the
 * session; a new video has a new URL and starts parallel again. Query strings
 * are never logged.
 */
@androidx.media3.common.util.UnstableApi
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
    /**
     * The proven single request feeds the player this many bytes before the
     * chunk engine starts probing. Half a megabyte lets the decoder start and
     * keeps the probe clear of the single request's next 1 MB bounded chunk,
     * so the two requests do not ask for the exact same range.
     */
    private static final long PARALLEL_AFTER_BYTES = 512L * 1024L;
    /**
     * The chunk engine must have buffered this much past the player's current
     * byte before the single request is closed. The first probe chunk is 1 MB,
     * so two contiguous megabytes can only exist after a second range request
     * delivered a full megabyte: one accepted request is not proof that the
     * server allows parallel delivery.
     */
    private static final long PARALLEL_PROOF_BYTES = 2L * 1024L * 1024L;
    /**
     * After the handoff, a 403 with less than this buffered ahead is not sent
     * through the request-shape ladder: the player would drain while the
     * ladder experiments. One request takes over instead.
     */
    private static final long LOW_BUFFER_BYTES = 2L * 1024L * 1024L;
    /** Hard cap on one probe; the progress and refusal rules normally end it sooner. */
    private static final long PARALLEL_PROBE_MAX_MS = 20000L;
    /** No new buffered bytes for this long ends the probe. */
    private static final long PARALLEL_PROBE_STALL_MS = 4000L;
    /** While the player is starving, the probe must progress faster than this. */
    private static final long PARALLEL_PROBE_STARVING_STALL_MS = 2000L;
    /** A chunk fill this far past the last checkpoint counts as probe progress. */
    private static final long PROBE_PROGRESS_BYTES = 64L * 1024L;
    /**
     * The probe waits this long for the per-video resolver measurement before
     * starting anyway. The single request keeps playing while it waits, so the
     * only cost of waiting is a later handoff - and the first chunk
     * connections get the measured resolver.
     */
    private static final long DNS_SETTLE_WAIT_MS = 10_000L;
    /** How long a refused URL stays single before it may prove itself again. */
    private static final long REFUSED_COOLDOWN_MS = 60_000L;
    /** A shorter cooldown once parallel has actually worked for this URL. */
    private static final long PROVEN_COOLDOWN_MS = 5_000L;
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
    private static final long FORBIDDEN_STALL_MS = 2000L;
    /** How long the engine may keep draining buffered chunks before the fallback. */
    private static final long DRAIN_TIMEOUT_MS = 2000L;
    /** A drain that stops receiving bytes for this long is a dead socket, not progress. */
    private static final long DRAIN_STALL_MS = 750L;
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
    // ConcurrentHashMap, not Map: Map.putIfAbsent is API 24, while the
    // ConcurrentMap method this actually needs exists on every supported API.
    private static final ConcurrentHashMap<String, UrlState> URL_STATES =
            new ConcurrentHashMap<>();
    /** Per host: connections allowed; lowered by each 429 or 503. */
    private static final ConcurrentHashMap<String, AtomicInteger> HOST_LIMITS =
            new ConcurrentHashMap<>();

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
         * stays on one stream for a cooldown, not for the session: a transient
         * refusal (sockets the server still counted) must not disable parallel
         * forever, and a seek must be able to try again.
         */
        volatile boolean parallelRefused;
        volatile long parallelRefusedAt;
        /**
         * Absolute end of a hard refusal (every request shape exhausted). Kept
         * separate from the soft cooldown so a later soft refusal on the same
         * failure path cannot shorten it.
         */
        volatile long parallelHardUntil;
        /** A handoff has succeeded for this URL at least once. */
        volatile boolean parallelProven;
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

        /** True while a refusal is recent enough to keep this URL single. */
        boolean parallelBlocked(long now) {
            if (parallelHardUntil > now) {
                return true;
            }
            if (!parallelRefused) {
                return false;
            }
            long cooldown = parallelProven ? PROVEN_COOLDOWN_MS : REFUSED_COOLDOWN_MS;
            return now - parallelRefusedAt < cooldown;
        }

        void refuseParallel() {
            refuseParallel(false);
        }

        /**
         * @param hard the request shapes were exhausted, so the refusal is not
         *     transient and the long cooldown applies even to a URL that has
         *     worked before
         */
        void refuseParallel(boolean hard) {
            long now = System.currentTimeMillis();
            parallelRefusedAt = now;
            if (hard) {
                // An absolute deadline, not a flag: a soft refusal that follows
                // the same failure must not shorten it.
                parallelHardUntil = now + REFUSED_COOLDOWN_MS;
            }
            // Last: the volatile write publishes the timestamp and deadline.
            parallelRefused = true;
        }
    }

    private final DataSource.Factory singleFactory;
    private final DataSource.Factory chunkFactory;
    @Nullable private final BufferSignals signals;
    /** Drops idle sockets after a parallel phase, so the server stops counting them. */
    @Nullable private final Runnable releasedSockets;
    private final DataSource single;
    private final List<TransferListener> transferListeners = new ArrayList<>();

    @Nullable private DataSpec dataSpec;
    @Nullable private Engine engine;
    private boolean singleOpen;
    /** The proven single request still feeds the player until the prefix is read. */
    private boolean parallelPending;
    /**
     * The chunk engine is downloading a proof while the single request keeps
     * feeding the player. The single is closed only after the engine has
     * buffered bytes past the player's position.
     */
    private boolean parallelProbing;
    private long parallelProbeAt;
    /** Starvation count when the probe started; a new stall tightens the deadline. */
    private long probeStarvationBase;
    /** Last buffered-ahead checkpoint that counted as probe progress. */
    private long probeProgressAhead;
    private long probeProgressAt;
    /** When the probe first waited for the resolver measurement; 0 before. */
    private long probeDnsAt;
    private long position;
    /** First byte of this open, used to measure the delivered prefix. */
    private long openPosition;
    /** Exclusive end of the open range, or LENGTH_UNSET. */
    private long endPosition = C.LENGTH_UNSET;
    private long totalLength = C.LENGTH_UNSET;
    /** The first response's headers, kept after the single request is closed. */
    private Map<String, List<String>> responseHeaders = Collections.emptyMap();

    private ParallelRangeDataSource(
            DataSource.Factory singleFactory,
            DataSource.Factory chunkFactory,
            @Nullable BufferSignals signals,
            @Nullable Runnable releasedSockets) {
        this.singleFactory = singleFactory;
        this.chunkFactory = chunkFactory;
        this.signals = signals;
        this.releasedSockets = releasedSockets;
        this.single = singleFactory.createDataSource();
    }

    /**
     * Drops idle connections after a request path is retired. OkHttp keeps a
     * closed connection alive for minutes; a server that counts connections
     * then refuses the next request with 403 even though the app closed
     * everything it owns.
     */
    private void releaseSockets() {
        Runnable hook = releasedSockets;
        if (hook == null) {
            return;
        }
        try {
            hook.run();
        } catch (RuntimeException error) {
            Log.w(TAG, "Releasing idle sockets failed", error);
        }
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
        openPosition = dataSpec.position;
        parallelPending = false;
        parallelProbing = false;
        parallelProbeAt = 0L;
        probeDnsAt = 0L;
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
                // A 403 is a refusal, not congestion: retry it quickly so a
                // genuinely blocked stream reaches the error card instead of
                // leaving the player on a spinner. Rate limits keep the longer
                // backoff because the server asked for time.
                long retryDelayMs = e.responseCode == 403
                        ? 500L << (attempt - 1)
                        : 1000L << (attempt - 1);
                try {
                    Thread.sleep(retryDelayMs);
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
            boolean canParallel = !isPixeldrain(dataSpec.uri)
                    && state.rangeProven && !state.unsuitable
                    && !state.parallelBlocked(System.currentTimeMillis())
                    && limit > 1
                    && state.connectionCap > 1
                    && endPosition != C.LENGTH_UNSET && endPosition > position;
            if (canParallel) {
                // The request that just opened the stream is the one shape the
                // server accepted. Keep it feeding the player and hand over to
                // chunks only after a small prefix: the first picture must
                // never depend on a chunk request the same server may refuse.
                parallelPending = true;
                int used = Math.min(MAX_CONNECTIONS,
                        Math.min(limit, state.connectionCap));
                logDecision(state, "parallel-pending-" + used + modeSuffix(state),
                        String.format(Locale.US,
                        "Parallel %dx range%s: host=%s total=%.1f GB from=%.1f GB "
                                + "(one request first)",
                        used, modeSuffix(state), host(dataSpec.uri),
                        totalLength / 1e9, position / 1e9));
                setDiagnostics(String.format(Locale.US,
                        "parallel %dx%s - one request first", used, modeSuffix(state)));
            } else if (state.unsuitable) {
                logDecision(state, "single-norange", String.format(Locale.US,
                        "Single: host=%s total=%s (server ignores byte ranges)",
                        host(dataSpec.uri),
                        totalLength > 0
                                ? String.format(Locale.US, "%.1f GB", totalLength / 1e9)
                                : "unknown"));
                setDiagnostics("single - server ignores ranges");
            } else if (isPixeldrain(dataSpec.uri)) {
                logDecision(state, "single-pixeldrain", String.format(Locale.US,
                        "Single: host=%s (Pixeldrain refuses parallel ranges)",
                        host(dataSpec.uri)));
                setDiagnostics("single - Pixeldrain");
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
        if (spec == null || isPixeldrain(spec.uri)) {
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
        // A probe that has already covered the player's next bytes can take
        // over before the single request blocks again. This is what keeps a
        // slow single response from delaying a proven chunk engine.
        if (parallelProbing) {
            maybeActivateParallel();
        }
        if (engine != null && !parallelProbing) {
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
        } catch (IOException error) {
            if (!parallelProbing) {
                throw error;
            }
            read = recoverSingleAfterProbeFailure(buffer, offset, length, error);
        } catch (RuntimeException error) {
            if (!parallelProbing) {
                throw new IOException("Could not read the stream", error);
            }
            read = recoverSingleAfterProbeFailure(buffer, offset, length, error);
        }
        if (read > 0) {
            position += read;
            maybeStartParallelProbe();
            maybeActivateParallel();
        }
        return read;
    }

    /**
     * Keeps playback alive when the proven single request fails while a probe
     * is running. The extra chunk requests can make a one-connection server
     * refuse the single's next bounded range; the film must not stop for a
     * delivery experiment. The probe is abandoned for this URL and the single
     * is reopened at the exact byte the player reached.
     */
    private int recoverSingleAfterProbeFailure(
            byte[] buffer, int offset, int length, Exception error) throws IOException {
        Log.i(TAG, "Single read failed during the parallel probe; staying single", error);
        abandonProbe();
        reopenSingle();
        try {
            return single.read(buffer, offset, length);
        } catch (RuntimeException second) {
            throw new IOException("Could not read the stream", second);
        }
    }

    /**
     * Drops a probe that has not proved itself and keeps this URL on the
     * request that was already feeding the player. Called when the probe's
     * extra requests disturb the single or when the engine cannot get ahead.
     */
    private void abandonProbe() {
        parallelPending = false;
        parallelProbing = false;
        parallelProbeAt = 0L;
        Engine current = engine;
        engine = null;
        if (current != null) {
            current.close();
        }
        releaseSockets();
        DataSpec spec = dataSpec;
        if (spec != null && isProgressiveMedia(spec)) {
            urlState(spec.uri).refuseParallel();
        }
    }

    /**
     * Starts the chunk engine while the proven single request keeps feeding the
     * player. The engine is only a candidate until it has buffered a prefix
     * past the player's position; see {@link #maybeActivateParallel()}.
     */
    private void maybeStartParallelProbe() {
        if (!parallelPending || parallelProbing || engine != null) {
            return;
        }
        if (position - openPosition < PARALLEL_AFTER_BYTES) {
            return;
        }
        if (signals != null && !signals.playbackReady.get()) {
            // The first picture does not depend on the next read yet. Probing
            // now competes with the start of the film for the same sockets.
            return;
        }
        if (signals != null && !signals.dnsSettled.get()) {
            // Give the per-video resolver measurement a bounded head start so
            // the first chunk connections use the measured answer. The single
            // request keeps playing; only the handoff waits.
            long now = System.currentTimeMillis();
            if (probeDnsAt == 0L) {
                probeDnsAt = now;
            }
            if (now - probeDnsAt < DNS_SETTLE_WAIT_MS) {
                return;
            }
        }
        DataSpec spec = dataSpec;
        if (spec == null || endPosition == C.LENGTH_UNSET || position >= endPosition) {
            parallelPending = false;
            return;
        }
        UrlState state = urlState(spec.uri);
        if (state.unsuitable || state.parallelBlocked(System.currentTimeMillis())) {
            parallelPending = false;
            return;
        }
        if (state.chunkRequestBytes == 0
                && RangeFallbackDataSource.requiresBoundedRanges(spec.uri)) {
            state.chunkRequestBytes = (int) RangeFallbackDataSource.CHUNK_SIZE;
        }
        parallelPending = false;
        parallelProbing = true;
        parallelProbeAt = System.currentTimeMillis();
        probeProgressAt = parallelProbeAt;
        probeProgressAhead = 0L;
        probeStarvationBase = signals == null ? 0L : signals.starvationCount.get();
        engine = new Engine(spec, position, endPosition, state);
        int used = Math.min(MAX_CONNECTIONS,
                Math.min(hostLimit(spec.uri).get(), state.connectionCap));
        logDecision(state, "parallel-probe-" + used + modeSuffix(state),
                String.format(Locale.US,
                        "Parallel %dx range%s: host=%s total=%.1f GB from=%.1f GB "
                                + "(proving while one request plays)",
                        used, modeSuffix(state), host(spec.uri),
                        totalLength / 1e9, position / 1e9));
        setDiagnostics(String.format(Locale.US,
                "parallel %dx%s - proving", used, modeSuffix(state)));
    }

    /**
     * Switches from the proven single request to the chunk engine only after
     * the engine has buffered every byte the player will read next. A refused
     * chunk therefore cannot interrupt playback: the single request was never
     * closed. If the engine fails or cannot get ahead, the single continues.
     */
    private void maybeActivateParallel() {
        if (!parallelProbing) {
            return;
        }
        Engine current = engine;
        if (current == null) {
            parallelProbing = false;
            return;
        }
        DataSpec spec = dataSpec;
        if (spec == null || position >= endPosition) {
            parallelProbing = false;
            parallelPending = false;
            engine = null;
            current.close();
            // The engine is gone; dropping its idle sockets here is the last
            // chance, because close() no longer sees an engine.
            releaseSockets();
            return;
        }
        long now = System.currentTimeMillis();
        long ahead = current.contiguousAhead();
        if (ahead >= probeProgressAhead + PROBE_PROGRESS_BYTES) {
            probeProgressAhead = ahead;
            probeProgressAt = now;
        }
        boolean starved = signals != null
                && signals.starvationCount.get() > probeStarvationBase;
        long stallLimit = starved
                ? PARALLEL_PROBE_STARVING_STALL_MS
                : PARALLEL_PROBE_STALL_MS;
        boolean noProgress = now - probeProgressAt >= stallLimit;
        boolean tooLong = now - parallelProbeAt >= PARALLEL_PROBE_MAX_MS;
        if (current.hasFailed()) {
            parallelProbing = false;
            parallelPending = false;
            engine = null;
            current.close();
            releaseSockets();
            // The chunk engine could not deliver while the single request was
            // still feeding. Keep the request that works: playback must not
            // wait for a server that refuses ranges.
            urlState(spec.uri).refuseParallel();
            Log.i(TAG, "Parallel probe failed; staying on one connection");
            setDiagnostics("single - parallel refused");
            return;
        }
        if (current.connectionsNow() < 2) {
            // One connection is not parallel: the chunk engine would reopen
            // requests the single request already keeps alive.
            parallelProbing = false;
            parallelPending = false;
            engine = null;
            current.close();
            releaseSockets();
            urlState(spec.uri).refuseParallel();
            Log.i(TAG, "Parallel probe has one connection; staying on one connection");
            setDiagnostics("single - parallel refused");
            return;
        }
        long coveredThrough = Math.min(endPosition, position + PARALLEL_PROOF_BYTES);
        if (current.skipToIfCovered(position, coveredThrough)) {
            // From here the engine is the only source, so a stall is its
            // failure and not a probe side effect.
            current.stopProving();
            closeSingleQuietly();
            // The single's socket is idle now; drop it so the server does not
            // count it against the chunk connections that follow.
            releaseSockets();
            parallelProbing = false;
            UrlState state = urlState(spec.uri);
            state.parallelProven = true;
            int used = Math.min(MAX_CONNECTIONS,
                    Math.min(hostLimit(spec.uri).get(), state.connectionCap));
            logDecision(state, "parallel-" + used + modeSuffix(state),
                    String.format(Locale.US,
                            "Parallel %dx range%s: host=%s total=%.1f GB from=%.1f GB "
                                    + "(proven)",
                            used, modeSuffix(state), host(spec.uri),
                            totalLength / 1e9, position / 1e9));
            setDiagnostics(String.format(Locale.US,
                    "parallel %dx%s", used, modeSuffix(state)));
            return;
        }
        if (noProgress || tooLong) {
            // The engine is not getting ahead of the proven request (or it has
            // run out of time). Keeping the request that is already playing is
            // the only smooth choice.
            parallelProbing = false;
            parallelPending = false;
            engine = null;
            current.close();
            releaseSockets();
            // Keep the URL single for a cooldown; a later open (a seek) may
            // try again once the refusal is no longer recent.
            urlState(spec.uri).refuseParallel();
            Log.i(TAG, noProgress
                    ? "Parallel probe made no progress; staying on one connection"
                    : "Parallel probe timed out; staying on one connection");
            setDiagnostics("single - parallel slower than one request");
        }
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
        parallelPending = false;
        parallelProbing = false;
        DataSpec spec = dataSpec;
        if (spec != null && isProgressiveMedia(spec)) {
            // This URL has already refused the chunk engine. Keep it on one
            // request for a cooldown: repeating the same refusal on every seek
            // is worse than losing parallel delivery for a while, but a
            // transient refusal must not disable it for the session.
            urlState(spec.uri).refuseParallel();
        }
        Engine failed = engine;
        engine = null;
        if (failed != null) {
            failed.close();
        }
        // The chunk sockets are closed now but OkHttp would keep them idle in
        // its pool; the server counts those against the reopened single.
        releaseSockets();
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
                // The closed chunk sockets are released within a moment on a
                // one-connection server. A short wait keeps a refused chunk
                // from turning into a visible rebuffer, while still giving the
                // server enough time to release the sockets the engine closed.
                long retryDelayMs = e.responseCode == 403
                        ? 500L << (attempt - 1)
                        : 1000L << (attempt - 1);
                try {
                    Thread.sleep(retryDelayMs);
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
        parallelPending = false;
        parallelProbing = false;
        parallelProbeAt = 0L;
        if (current != null) {
            current.close();
        }
        dataSpec = null;
        responseHeaders = Collections.emptyMap();
        try {
            if (singleOpen) {
                singleOpen = false;
                single.close();
            }
        } catch (RuntimeException error) {
            throw new IOException("Could not close the stream", error);
        } finally {
            if (current != null) {
                // A seek or a quality change ended a parallel phase: drop its
                // idle sockets even if closing the single request failed, so
                // the next open is not refused for connections the app no
                // longer uses.
                releaseSockets();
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

    /**
     * Pixeldrain answers a single range request fine and refuses several
     * concurrent ones (403), so it is the one host that must stay on the
     * single-request path: no parallel probe, no chunk engine.
     */
    private static boolean isPixeldrain(Uri uri) {
        return uri != null && host(uri).contains("pixeldrain.");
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
        private final long createdAt = System.currentTimeMillis();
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
        /**
         * The first chunk uses the same HTTP stack as the request that just
         * opened the film. That request is the one shape the server has already
         * accepted, so the probe cannot fail merely because it switched clients
         * before proving anything. Later chunks diversify to the parallel
         * sockets; if those are refused, the 403 ladder can return every chunk
         * to this proven stack.
         */
        @Nullable private Chunk firstChunk;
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
        /** The single request is still open and this engine is only a probe. */
        private volatile boolean proving = true;
        /** Starvation count at the handoff; a later stall ends the parallel phase. */
        private long starvationBase;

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
                    if (fallbackReason == null && !proving && signals != null
                            && signals.starvationCount.get() > starvationBase) {
                        // The parallel phase is starving the player. The
                        // chunks already downloaded are still drained below,
                        // then one request takes over.
                        fallbackReason = "playback stalled";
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
                                // one request takes over. The URL stays single
                                // for a cooldown; re-entering the same stall on
                                // every seek is worse than losing a parallel
                                // phase the server refuses, but a transient
                                // refusal must not disable it for the session.
                                state.refuseParallel();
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

        /** True once the engine has stopped without delivering anything usable. */
        boolean hasFailed() {
            synchronized (lock) {
                return closed || fallbackReason != null;
            }
        }

        /**
         * Marks the handoff: the engine now feeds the player alone. The
         * starvation baseline is taken first, so a stall that happened during
         * the probe is never blamed on the handoff.
         */
        void stopProving() {
            starvationBase = signals == null ? 0L : signals.starvationCount.get();
            proving = false;
        }

        /**
         * One second of the selected bitrate, clamped, for the 403 low-water
         * rule. Without a declared bitrate the fixed floor is used.
         */
        private long lowWaterBytes() {
            long bitrate = signals == null ? 0L : signals.selectedBitrateBitsPerSecond.get();
            if (bitrate <= 0) {
                return LOW_BUFFER_BYTES;
            }
            return Math.max(LOW_BUFFER_BYTES, Math.min(8L * 1024L * 1024L, bitrate / 8L));
        }

        /** Contiguous buffered bytes from the read position. Holds the lock. */
        private long contiguousAhead() {
            long contiguous = readPosition;
            for (Chunk chunk : chunks) {
                if (chunk.start + chunk.data.length <= contiguous) {
                    continue;
                }
                if (chunk.start > contiguous) {
                    break;
                }
                int offset = (int) (contiguous - chunk.start);
                int available = chunk.filled - offset;
                if (available <= 0) {
                    break;
                }
                contiguous += available;
                if (chunk.filled < chunk.data.length) {
                    break;
                }
            }
            return contiguous - readPosition;
        }

        /**
         * Skips the duplicate prefix the single request already delivered and
         * returns true only when the engine has buffered every byte through
         * {@code coveredThrough}. The single request is closed only after this
         * returns true, so an engine that has not delivered cannot interrupt
         * playback.
         */
        boolean skipToIfCovered(long target, long coveredThrough) {
            synchronized (lock) {
                if (closed || fallbackReason != null) {
                    return false;
                }
                long contiguous = readPosition;
                for (Chunk chunk : chunks) {
                    if (chunk.start + chunk.data.length <= contiguous) {
                        continue;
                    }
                    if (chunk.start > contiguous) {
                        break;
                    }
                    int offset = (int) (contiguous - chunk.start);
                    int available = chunk.filled - offset;
                    if (available <= 0) {
                        break;
                    }
                    contiguous += available;
                    if (chunk.filled < chunk.data.length) {
                        break;
                    }
                }
                if (contiguous < coveredThrough) {
                    return false;
                }
                while (readPosition < target) {
                    Chunk head = chunks.peekFirst();
                    if (head == null) {
                        return false;
                    }
                    long offsetInChunk = readPosition - head.start;
                    if (offsetInChunk < 0 || offsetInChunk > head.filled) {
                        return false;
                    }
                    int available = head.filled - (int) offsetInChunk;
                    if (available <= 0) {
                        return false;
                    }
                    int skip = (int) Math.min(target - readPosition, available);
                    readPosition += skip;
                    // Not counted as consumed: these bytes were already
                    // delivered by the single request, not by the engine. The
                    // window stays narrow until the player has actually read
                    // from the engine, so the head chunk keeps the workers.
                    if (readPosition >= head.end()) {
                        chunks.pollFirst();
                        windowBytes -= head.data.length;
                    }
                }
                schedule();
                lock.notifyAll();
                // schedule() may have hit the probe's hard cap just now. The
                // handoff must not close the single request for an engine that
                // has already given up.
                return fallbackReason == null;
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
            if (proving && System.currentTimeMillis() - createdAt >= PARALLEL_PROBE_MAX_MS) {
                // The hard cap must also hold while the player is not reading
                // (paused, or blocked inside the single request): otherwise the
                // Stats line stays on "proving" and the probe keeps sockets
                // that nobody is waiting for.
                state.refuseParallel();
                fallbackReason = "probe timed out";
                setDiagnostics("single - parallel slower than one request");
                lock.notifyAll();
                return;
            }
            int connections = connections();
            int window = window(connections);
            while (chunks.size() < window && nextChunkStart < end) {
                int size = (int) Math.min((long) nextChunkBytes, end - nextChunkStart);
                if (windowBytes + size > WINDOW_BYTES && !chunks.isEmpty()) {
                    break;
                }
                Chunk created = new Chunk(nextChunkStart, size);
                if (firstChunk == null) {
                    firstChunk = created;
                }
                chunks.addLast(created);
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

        /** The connection count the engine may use right now. */
        int connectionsNow() {
            synchronized (lock) {
                return connections();
            }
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
            if (proving) {
                // The probe needs a 2 MB lead against a single request that
                // is still playing. Every allowed socket adds its own share on
                // a host that shapes connections, so using all of them is what
                // lets a slow host prove itself inside the deadline.
                return connections;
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
                        viaSingle = state.chunkViaSingleFactory || chunk == firstChunk;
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
                if (proving) {
                    // The single request is feeding the player. A rate-limited
                    // extra request is not worth another probe window.
                    fail("server limits connections");
                    return;
                }
                // A refused request is not a failure of the chunk; wait and retry.
                chunk.notBefore = now + 1000L * Math.min(8, 1 << Math.min(3, chunk.attempts));
                chunk.attempts = Math.min(chunk.attempts + 1, MAX_CHUNK_ATTEMPTS - 1);
                return;
            } else if (status == 403) {
                if (proving) {
                    // The request that opened the film is still feeding the
                    // player and the server refused an extra one. That is the
                    // server declining concurrency, not a range shape. The
                    // one shape still worth trying is the shared client: on
                    // an HTTP/2 connection it multiplexes onto the socket the
                    // film already uses instead of opening a second one, and
                    // it is the only parallel mode a one-connection server can
                    // accept.
                    if (!state.chunkViaSingleFactory && chunk != firstChunk) {
                        state.chunkViaSingleFactory = true;
                        state.forbiddenStep++;
                        chunk.attempts = Math.min(chunk.attempts + 1, MAX_CHUNK_ATTEMPTS - 1);
                        chunk.notBefore = now;
                        Log.i(TAG, "Server answered 403 during the probe; "
                                + "retrying on the shared HTTP/2 client");
                        return;
                    }
                    state.refuseParallel(true);
                    Log.i(TAG, "Server answered 403 during the probe; "
                            + "staying on one connection");
                    fail("HTTP 403");
                    return;
                }
                if (contiguousAhead() < lowWaterBytes()) {
                    // The ladder would retry for seconds while the player
                    // drains. With this little buffered ahead, one request is
                    // the smoother answer.
                    state.refuseParallel();
                    Log.i(TAG, "Server answered 403 with a thin buffer; "
                            + "staying on one connection");
                    fail("HTTP 403");
                    return;
                }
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
                            state.refuseParallel(true);
                            Log.i(TAG, "Server answered 403; every request shape was refused");
                            fail("HTTP 403");
                            return;
                        }
                    } else if (forbiddenBursts > MAX_FORBIDDEN_BURSTS) {
                        state.refuseParallel(true);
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
        @Nullable private final BufferSignals signals;
        @Nullable private final Runnable releasedSockets;

        public Factory(
                DataSource.Factory singleFactory,
                DataSource.Factory chunkFactory) {
            this(singleFactory, chunkFactory, null, null);
        }

        public Factory(
                DataSource.Factory singleFactory,
                DataSource.Factory chunkFactory,
                @Nullable BufferSignals signals) {
            this(singleFactory, chunkFactory, signals, null);
        }

        public Factory(
                DataSource.Factory singleFactory,
                DataSource.Factory chunkFactory,
                @Nullable BufferSignals signals,
                @Nullable Runnable releasedSockets) {
            this.singleFactory = singleFactory;
            this.chunkFactory = chunkFactory;
            this.signals = signals;
            this.releasedSockets = releasedSockets;
        }

        @Override
        public DataSource createDataSource() {
            return new ParallelRangeDataSource(
                    singleFactory, chunkFactory, signals, releasedSockets);
        }
    }
}
