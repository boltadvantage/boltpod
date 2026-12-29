package de.danoeh.antennapod.playback.service.internal;

import android.content.Context;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.OptIn;
import androidx.media3.common.C;
import androidx.media3.common.audio.BaseAudioProcessor;
import androidx.media3.common.util.UnstableApi;
import de.danoeh.antennapod.profanity.ProfanityStore;

import java.nio.ByteBuffer;

/**
 * Silences the parts of the audio stream that contain unwanted words.
 */
@OptIn(markerClass = UnstableApi.class)
public class ProfanityMuteProcessor extends BaseAudioProcessor {
    private static final String TAG = "ProfanityMuteProcessor";
    private static final long RENDERER_OFFSET_US = 1_000_000_000_000L;
    private static final long RELOAD_INTERVAL_US = 10_000_000L;
    private final Context context;
    private volatile long requestedMediaId = -1;
    private long loadedMediaId = -1;
    private long[] ranges;
    private long streamStartUs;
    private long framesSinceFlush;
    private long framesSinceLoad;

    public ProfanityMuteProcessor(@NonNull Context context) {
        this.context = context.getApplicationContext();
    }

    public void setMediaId(long mediaId) {
        requestedMediaId = mediaId;
    }

    @NonNull
    @Override
    protected AudioFormat onConfigure(@NonNull AudioFormat inputAudioFormat) {
        if (inputAudioFormat.encoding != C.ENCODING_PCM_16BIT) {
            return AudioFormat.NOT_SET;
        }
        return inputAudioFormat;
    }

    @Override
    protected void onFlush(@NonNull StreamMetadata streamMetadata) {
        streamStartUs = streamMetadata.positionOffsetUs;
        if (streamStartUs >= RENDERER_OFFSET_US) {
            streamStartUs -= RENDERER_OFFSET_US;
        }
        framesSinceFlush = 0;
        Log.d(TAG, "Stream starts at " + streamStartUs);
    }

    @Override
    public void queueInput(@NonNull ByteBuffer inputBuffer) {
        int size = inputBuffer.remaining();
        if (size == 0) {
            return;
        }
        final int rate = inputAudioFormat.sampleRate;
        final int frameSize = inputAudioFormat.bytesPerFrame;
        final int frames = size / frameSize;
        loadRangesIfNeeded(frames, rate);
        ByteBuffer output = replaceOutputBuffer(size);
        output.put(inputBuffer);
        if (ranges != null) {
            long bufferStartMs = (streamStartUs + framesSinceFlush * 1_000_000L / rate) / 1000;
            long bufferEndMs = bufferStartMs + frames * 1000L / rate + 1;
            for (int i = 0; i < ranges.length; i += 2) {
                if (ranges[i] >= bufferEndMs) {
                    break;
                }
                if (ranges[i + 1] <= bufferStartMs) {
                    continue;
                }
                int from = (int) Math.max(0, (ranges[i] - bufferStartMs) * rate / 1000);
                int to = (int) Math.min(frames, (ranges[i + 1] - bufferStartMs) * rate / 1000);
                for (int position = from * frameSize; position < to * frameSize; position++) {
                    output.put(position, (byte) 0);
                }
            }
        }
        output.flip();
        framesSinceFlush += frames;
    }

    private void loadRangesIfNeeded(int frames, int rate) {
        long mediaId = requestedMediaId;
        framesSinceLoad += frames;
        if (mediaId == loadedMediaId && (ranges != null || framesSinceLoad * 1_000_000L / rate < RELOAD_INTERVAL_US)) {
            return;
        }
        loadedMediaId = mediaId;
        framesSinceLoad = 0;
        ranges = mediaId < 0 ? null : ProfanityStore.loadMuteRanges(context, mediaId);
        if (ranges != null) {
            Log.d(TAG, "Muting " + ranges.length / 2 + " parts of media " + mediaId);
        }
    }
}
