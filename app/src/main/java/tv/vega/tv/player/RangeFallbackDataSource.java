package tv.vega.tv.player;

import android.net.Uri;

import androidx.annotation.Nullable;
import androidx.media3.common.C;
import androidx.media3.datasource.DataSource;
import androidx.media3.datasource.DataSpec;
import androidx.media3.datasource.HttpDataSource;
import androidx.media3.datasource.TransferListener;

import java.io.EOFException;
import java.io.IOException;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Learns bounded-range loading only after a rejected GET succeeds with a valid
 * HTTP 206.
 *
 * <p>Some hosts behind a CDN answer a large open-ended GET
 * ({@code Range: bytes=N-}) with 403 while allowing a bounded range
 * ({@code Range: bytes=N-M}). Seeking, resuming and switching quality all
 * reopen at a non-zero position, so every one of them used to surface as a
 * playback 403 even though the file itself was still readable. This source
 * follows the official client's rule: a 403 alone does not establish range
 * support, so it probes one 1 MB bounded range at the failed position and only
 * switches the URL to bounded loading when that probe returns a valid 206.
 *
 * <p>A learned URL is served in 1 MB chunks for the rest of the session,
 * including later seeks, so one refused open cannot poison every later video
 * on the same host. If the probe also fails, the original 403 is rethrown
 * unchanged; the player then offers the honest "choose another server" card.
 */
@androidx.media3.common.util.UnstableApi
public final class RangeFallbackDataSource implements DataSource {
    static final long CHUNK_SIZE = 1024L * 1024L;
    private static final Pattern RANGE = Pattern.compile("bytes (\\d+)-(\\d+)/(\\d+)");
    /** At most this many learned URLs; the map is cleared rather than grown. */
    private static final int MAX_LEARNED_URLS = 128;
    private static final Map<String, Long> BOUNDED_URLS = new ConcurrentHashMap<>();

    private final DataSource upstream;
    @Nullable private DataSpec spec;
    private long position;
    private long remaining;
    private long chunkRemaining;
    private long totalLength = C.LENGTH_UNSET;
    private boolean bounded;
    private boolean upstreamOpen;

    private RangeFallbackDataSource(DataSource upstream) {
        this.upstream = upstream;
    }

    /** True when this URL is known to require bounded range requests. */
    public static boolean requiresBoundedRanges(Uri uri) {
        return BOUNDED_URLS.containsKey(uri.toString());
    }

    @Override
    public void addTransferListener(TransferListener transferListener) {
        upstream.addTransferListener(transferListener);
    }

    @Override
    public long open(DataSpec dataSpec) throws IOException {
        if (upstreamOpen) {
            // Media3 normally closes first, but a caller that reopens must not
            // leak the previous request.
            try {
                closeUpstream();
            } catch (IOException ignored) {
                // The new open replaces this state entirely.
            }
        }
        spec = dataSpec;
        position = dataSpec.position;
        bounded = false;
        remaining = 0;
        chunkRemaining = 0;
        totalLength = C.LENGTH_UNSET;

        Long knownLength = BOUNDED_URLS.get(dataSpec.uri.toString());
        if (dataSpec.httpMethod == DataSpec.HTTP_METHOD_GET
                && knownLength != null && knownLength > position) {
            totalLength = knownLength;
            remaining = requestedRemaining();
            bounded = true;
            openChunk(Math.min(CHUNK_SIZE, remaining));
            return remaining;
        }

        upstreamOpen = true;
        try {
            return upstream.open(dataSpec);
        } catch (HttpDataSource.InvalidResponseCodeException original) {
            // A 403 alone does not establish range support. Probe only a failed
            // media GET: a small bounded request has nothing to learn, and a
            // gzip-flagged request is a playlist, key or subtitle rather than a
            // video. Recovering those in byte ranges could hand a compressed
            // text resource to the parser in pieces, so leave them untouched.
            if (original.responseCode != 403
                    || dataSpec.httpMethod != DataSpec.HTTP_METHOD_GET
                    || (dataSpec.flags & DataSpec.FLAG_ALLOW_GZIP) != 0
                    || (dataSpec.length != C.LENGTH_UNSET
                            && dataSpec.length <= CHUNK_SIZE)) {
                throw original;
            }
            try {
                closeUpstream();
                long probeLength = dataSpec.length == C.LENGTH_UNSET
                        ? CHUNK_SIZE
                        : Math.min(CHUNK_SIZE, dataSpec.length);
                openChunk(probeLength);
                remaining = requestedRemaining();
                bounded = true;
                if (BOUNDED_URLS.size() >= MAX_LEARNED_URLS) {
                    BOUNDED_URLS.clear();
                }
                BOUNDED_URLS.put(dataSpec.uri.toString(), totalLength);
                return remaining;
            } catch (IOException probeFailure) {
                try {
                    closeUpstream();
                } catch (IOException closeFailure) {
                    probeFailure.addSuppressed(closeFailure);
                }
                original.addSuppressed(probeFailure);
                throw original;
            }
        }
    }

    private long requestedRemaining() {
        long available = totalLength - position;
        if (spec == null || spec.length == C.LENGTH_UNSET) {
            return available;
        }
        return Math.min(available, spec.length);
    }

    /**
     * Opens one bounded range at the current position and validates the 206.
     *
     * <p>A shorter range than requested is accepted: some hosts cap a range
     * response, and the next request simply continues from the byte this one
     * stopped at. What is rejected is a response that does not start at the
     * requested byte or that carries no usable total.
     */
    private void openChunk(long length) throws IOException {
        upstreamOpen = true;
        DataSpec request = spec.buildUpon()
                .setPosition(position)
                .setLength(length)
                .build();
        upstream.open(request);
        long[] range = responseRange();
        if (range == null || range[0] != position || range[1] < position
                || range[2] <= position || range[1] >= range[2]) {
            BOUNDED_URLS.remove(spec.uri.toString());
            throw new IOException("Server did not return the requested bounded range");
        }
        totalLength = range[2];
        chunkRemaining = range[1] - position + 1;
    }

    @Nullable
    private long[] responseRange() {
        for (Map.Entry<String, List<String>> header
                : upstream.getResponseHeaders().entrySet()) {
            if (header.getKey() == null
                    || !header.getKey().equalsIgnoreCase("Content-Range")
                    || header.getValue().size() != 1) {
                continue;
            }
            Matcher match = RANGE.matcher(header.getValue().get(0).trim());
            if (!match.matches()) {
                return null;
            }
            try {
                return new long[] {
                        Long.parseLong(match.group(1)),
                        Long.parseLong(match.group(2)),
                        Long.parseLong(match.group(3)),
                };
            } catch (NumberFormatException error) {
                return null;
            }
        }
        return null;
    }

    @Override
    public int read(byte[] buffer, int offset, int length) throws IOException {
        if (!bounded) {
            return upstream.read(buffer, offset, length);
        }
        if (length == 0) {
            return 0;
        }
        if (remaining == 0) {
            return C.RESULT_END_OF_INPUT;
        }
        if (chunkRemaining == 0) {
            closeUpstream();
            openChunk(Math.min(CHUNK_SIZE, remaining));
        }
        int read = upstream.read(buffer, offset, (int) Math.min(length, chunkRemaining));
        if (read == C.RESULT_END_OF_INPUT) {
            throw new EOFException("Bounded response ended before the requested bytes");
        }
        if (read <= 0) {
            // A zero-byte read would leave the player spinning forever.
            throw new IOException("No data from the bounded range");
        }
        position += read;
        remaining -= read;
        chunkRemaining -= read;
        return read;
    }

    @Nullable
    @Override
    public Uri getUri() {
        return spec == null ? null : spec.uri;
    }

    @Override
    public Map<String, List<String>> getResponseHeaders() {
        return upstreamOpen ? upstream.getResponseHeaders() : Collections.emptyMap();
    }

    private void closeUpstream() throws IOException {
        if (!upstreamOpen) {
            return;
        }
        upstreamOpen = false;
        upstream.close();
    }

    @Override
    public void close() throws IOException {
        spec = null;
        bounded = false;
        remaining = 0;
        chunkRemaining = 0;
        closeUpstream();
    }

    /** Wraps the header-aware factory so every media request gets the 403 recovery. */
    public static final class Factory implements DataSource.Factory {
        private final DataSource.Factory upstream;

        public Factory(DataSource.Factory upstream) {
            this.upstream = upstream;
        }

        @Override
        public DataSource createDataSource() {
            return new RangeFallbackDataSource(upstream.createDataSource());
        }
    }
}
