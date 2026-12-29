package de.danoeh.antennapod.profanity;

import android.app.Notification;
import android.content.Context;
import android.content.pm.ServiceInfo;
import android.media.AudioFormat;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.core.app.NotificationCompat;
import androidx.work.BackoffPolicy;
import androidx.work.ExistingWorkPolicy;
import androidx.work.ForegroundInfo;
import androidx.work.OneTimeWorkRequest;
import androidx.work.WorkManager;
import androidx.work.Worker;
import androidx.work.WorkerParameters;
import de.danoeh.antennapod.event.FeedItemEvent;
import de.danoeh.antennapod.model.feed.FeedItem;
import de.danoeh.antennapod.model.feed.FeedItemFilter;
import de.danoeh.antennapod.model.feed.FeedMedia;
import de.danoeh.antennapod.model.feed.SortOrder;
import de.danoeh.antennapod.storage.database.DBReader;
import de.danoeh.antennapod.storage.database.DBWriter;
import de.danoeh.antennapod.ui.notifications.NotificationUtils;
import org.greenrobot.eventbus.EventBus;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.LibVosk;
import org.vosk.LogLevel;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;

/**
 * Recognizes the words of downloaded episodes in the background and stores their timings,
 * so that the player can mute unwanted words.
 */
public class ProfanityWorker extends Worker {
    private static final String TAG = "ProfanityWorker";
    private static final String WORK_ID = "ProfanityFilter";
    private static final int SAMPLE_RATE = 16000;
    private static final String ORIGINAL_APP_FOLDER = "/de.danoeh.antennapod/";
    private boolean foreground = false;
    private int lastProgress = -1;

    public ProfanityWorker(@NonNull Context context, @NonNull WorkerParameters params) {
        super(context, params);
    }

    /**
     * Called when an episode was downloaded. Discards old timings of that episode and starts processing.
     */
    public static void onDownloaded(@NonNull Context context, long mediaId) {
        ProfanityStore.delete(context, mediaId);
        enqueue(context);
    }

    public static void enqueue(@NonNull Context context) {
        enqueue(context, ExistingWorkPolicy.APPEND_OR_REPLACE);
    }

    /**
     * Processes downloaded episodes that have not been processed yet, unless that is already in progress.
     */
    public static void enqueueIfIdle(@NonNull Context context) {
        enqueue(context, ExistingWorkPolicy.KEEP);
    }

    private static void enqueue(@NonNull Context context, ExistingWorkPolicy policy) {
        if (!ProfanityStore.isEnabled(context)) {
            return;
        }
        OneTimeWorkRequest request = new OneTimeWorkRequest.Builder(ProfanityWorker.class)
                .setBackoffCriteria(BackoffPolicy.LINEAR, 1, TimeUnit.MINUTES)
                .build();
        WorkManager.getInstance(context).enqueueUniqueWork(WORK_ID, policy, request);
    }

    @NonNull
    @Override
    public Result doWork() {
        Context context = getApplicationContext();
        if (!ProfanityStore.isEnabled(context)) {
            return Result.success();
        }
        try {
            setForegroundAsync(createForegroundInfo(null, 0)).get();
            foreground = true;
        } catch (ExecutionException | InterruptedException | RuntimeException e) {
            Log.d(TAG, "Running without foreground service: " + e);
        }
        relinkImportedDownloads(context);
        LibVosk.setLogLevel(LogLevel.WARNINGS);
        Set<Long> skipped = new HashSet<>();
        try (Model model = SpeechModel.open(context)) {
            while (!isStopped()) {
                FeedMedia media = findNext(context, skipped);
                if (media == null) {
                    break;
                }
                try {
                    lastProgress = -1;
                    if (!transcribe(context, model, media)) {
                        return Result.retry();
                    }
                    if (media.getItem() != null) {
                        EventBus.getDefault().post(new FeedItemEvent(Collections.singletonList(media.getItem()), false));
                    }
                } catch (IOException | RuntimeException e) {
                    Log.e(TAG, "Unable to process " + media.getLocalFileUrl(), e);
                    skipped.add(media.getId());
                    markFailed(context, media.getId());
                }
            }
        } catch (IOException e) {
            Log.e(TAG, "Unable to open speech model", e);
            return Result.retry();
        }
        if (isStopped()) {
            return Result.retry();
        }
        prune(context);
        return Result.success();
    }

    /**
     * After importing an AntennaPod database, downloaded files are still expected in the folder of AntennaPod.
     * If the files were moved to the same place in the folder of this app, point the database to them.
     */
    private void relinkImportedDownloads(Context context) {
        if (ORIGINAL_APP_FOLDER.equals("/" + context.getPackageName() + "/")) {
            return;
        }
        List<File> ownFolders = new ArrayList<>();
        for (File folder : context.getExternalFilesDirs(null)) {
            if (folder != null) {
                ownFolders.add(folder);
            }
        }
        for (File folder : context.getExternalMediaDirs()) {
            if (folder != null) {
                new File(folder, "media").mkdirs();
                ownFolders.add(folder);
            }
        }
        List<FeedItem> items = DBReader.getEpisodes(0, Integer.MAX_VALUE,
                new FeedItemFilter(FeedItemFilter.DOWNLOADED), SortOrder.DATE_NEW_OLD);
        for (FeedItem item : items) {
            FeedMedia media = item.getMedia();
            if (media == null || media.getLocalFileUrl() == null || media.fileExists()
                    || !media.getLocalFileUrl().contains(ORIGINAL_APP_FOLDER)) {
                continue;
            }
            String url = media.getLocalFileUrl();
            String relativePath = url.substring(url.indexOf(ORIGINAL_APP_FOLDER) + ORIGINAL_APP_FOLDER.length());
            if (relativePath.startsWith("files/")) {
                relativePath = relativePath.substring("files/".length());
            }
            for (File folder : ownFolders) {
                File movedFile = new File(folder, relativePath);
                if (!movedFile.exists()) {
                    continue;
                }
                media.setLocalFileUrl(movedFile.getAbsolutePath());
                try {
                    DBWriter.setFeedMedia(media).get();
                } catch (ExecutionException | InterruptedException e) {
                    Log.e(TAG, "Unable to relink " + movedFile, e);
                }
                break;
            }
        }
    }

    @Nullable
    private FeedMedia findNext(Context context, Set<Long> skipped) {
        List<FeedItem> items = DBReader.getEpisodes(0, Integer.MAX_VALUE,
                new FeedItemFilter(FeedItemFilter.DOWNLOADED), SortOrder.DATE_NEW_OLD);
        for (FeedItem item : items) {
            FeedMedia media = item.getMedia();
            if (media == null || !media.fileExists() || skipped.contains(media.getId())
                    || ProfanityStore.getWordsFile(context, media.getId()).exists()
                    || ProfanityStore.getFailedFile(context, media.getId()).exists()) {
                continue;
            }
            return media;
        }
        return null;
    }

    private void markFailed(Context context, long mediaId) {
        ProfanityStore.getPartFile(context, mediaId).delete();
        try (Writer writer = new OutputStreamWriter(new FileOutputStream(
                ProfanityStore.getFailedFile(context, mediaId)), StandardCharsets.UTF_8)) {
            writer.write("#failed\n");
        } catch (IOException e) {
            Log.e(TAG, "Unable to mark as failed", e);
        }
    }

    private void prune(Context context) {
        File[] files = ProfanityStore.getDirectory(context).listFiles();
        if (files == null) {
            return;
        }
        for (File file : files) {
            String name = file.getName();
            int dot = name.indexOf('.');
            if (dot <= 0) {
                continue;
            }
            try {
                FeedMedia media = DBReader.getFeedMedia(Long.parseLong(name.substring(0, dot)));
                if (media == null || !media.fileExists()) {
                    file.delete();
                }
            } catch (NumberFormatException e) {
                file.delete();
            }
        }
    }

    private long readCheckpoint(File part) {
        long position = 0;
        if (!part.exists()) {
            return position;
        }
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(part), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith(ProfanityStore.CHECKPOINT_PREFIX)) {
                    position = Long.parseLong(line.substring(ProfanityStore.CHECKPOINT_PREFIX.length()));
                }
            }
        } catch (IOException | NumberFormatException e) {
            part.delete();
            return 0;
        }
        return position;
    }

    /**
     * Recognizes the words of one episode.
     * @return false if the worker was stopped before the episode was completed
     */
    private boolean transcribe(Context context, Model model, FeedMedia media) throws IOException {
        File part = ProfanityStore.getPartFile(context, media.getId());
        final long resumeMs = Math.max(0, readCheckpoint(part) - 2000);
        MediaExtractor extractor = new MediaExtractor();
        MediaCodec codec = null;
        try (Recognizer recognizer = new Recognizer(model, SAMPLE_RATE);
                Writer writer = new OutputStreamWriter(new FileOutputStream(part, true), StandardCharsets.UTF_8)) {
            recognizer.setWords(true);
            extractor.setDataSource(media.getLocalFileUrl());
            MediaFormat format = null;
            String mime = null;
            for (int i = 0; i < extractor.getTrackCount(); i++) {
                MediaFormat trackFormat = extractor.getTrackFormat(i);
                String trackMime = trackFormat.getString(MediaFormat.KEY_MIME);
                if (trackMime != null && trackMime.startsWith("audio/")) {
                    extractor.selectTrack(i);
                    format = trackFormat;
                    mime = trackMime;
                    break;
                }
            }
            if (format == null) {
                throw new IOException("No audio track");
            }
            final long durationUs = format.containsKey(MediaFormat.KEY_DURATION)
                    ? format.getLong(MediaFormat.KEY_DURATION) : 0;
            int channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
            int rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE);
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(format, null, null, 0);
            codec.start();

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false;
            boolean outputDone = false;
            long baseMs = -1;
            long fedSamples = 0;
            short[] mono = new short[0];
            long sum = 0;
            int sumCount = 0;
            int phase = 0;
            while (!outputDone) {
                if (isStopped()) {
                    return false;
                }
                if (!inputDone) {
                    int inputIndex = codec.dequeueInputBuffer(10000);
                    if (inputIndex >= 0) {
                        ByteBuffer inputBuffer = codec.getInputBuffer(inputIndex);
                        int size = inputBuffer == null ? -1 : extractor.readSampleData(inputBuffer, 0);
                        if (size < 0) {
                            codec.queueInputBuffer(inputIndex, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            codec.queueInputBuffer(inputIndex, 0, size, extractor.getSampleTime(), 0);
                            extractor.advance();
                        }
                    }
                }
                int outputIndex = codec.dequeueOutputBuffer(info, 10000);
                if (outputIndex == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat outputFormat = codec.getOutputFormat();
                    channels = outputFormat.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                    rate = outputFormat.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (outputFormat.containsKey("pcm-encoding")
                            && outputFormat.getInteger("pcm-encoding") != AudioFormat.ENCODING_PCM_16BIT) {
                        throw new IOException("Unsupported sample format");
                    }
                } else if (outputIndex >= 0) {
                    ByteBuffer outputBuffer = codec.getOutputBuffer(outputIndex);
                    long timeMs = info.presentationTimeUs / 1000;
                    if (outputBuffer != null && info.size > 0 && timeMs >= resumeMs) {
                        if (baseMs < 0) {
                            baseMs = timeMs;
                        }
                        outputBuffer.position(info.offset);
                        outputBuffer.limit(info.offset + info.size);
                        ShortBuffer samples = outputBuffer.order(ByteOrder.nativeOrder()).asShortBuffer();
                        int frames = samples.remaining() / channels;
                        int needed = frames * (SAMPLE_RATE / rate + 1) + 2;
                        if (mono.length < needed) {
                            mono = new short[needed];
                        }
                        int count = 0;
                        for (int frame = 0; frame < frames; frame++) {
                            int frameSum = 0;
                            for (int channel = 0; channel < channels; channel++) {
                                frameSum += samples.get();
                            }
                            sum += frameSum / channels;
                            sumCount++;
                            phase += SAMPLE_RATE;
                            if (phase >= rate) {
                                short value = (short) (sum / sumCount);
                                while (phase >= rate) {
                                    phase -= rate;
                                    mono[count++] = value;
                                }
                                sum = 0;
                                sumCount = 0;
                            }
                        }
                        fedSamples += count;
                        if (count > 0 && recognizer.acceptWaveForm(mono, count)) {
                            writeWords(writer, recognizer.getResult(), baseMs);
                            writer.write(ProfanityStore.CHECKPOINT_PREFIX
                                    + (baseMs + fedSamples * 1000 / SAMPLE_RATE) + "\n");
                            writer.flush();
                        }
                        updateProgress(media, info.presentationTimeUs, durationUs);
                    }
                    codec.releaseOutputBuffer(outputIndex, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outputDone = true;
                    }
                }
            }
            if (baseMs >= 0) {
                writeWords(writer, recognizer.getFinalResult(), baseMs);
            }
            writer.flush();
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (IllegalStateException e) {
                    Log.d(TAG, "Codec was not running");
                }
                codec.release();
            }
            extractor.release();
        }
        File words = ProfanityStore.getWordsFile(context, media.getId());
        if (!part.renameTo(words)) {
            throw new IOException("Unable to store word timings");
        }
        return true;
    }

    private void writeWords(Writer writer, String json, long baseMs) throws IOException {
        try {
            JSONArray result = new JSONObject(json).optJSONArray("result");
            if (result == null) {
                return;
            }
            for (int i = 0; i < result.length(); i++) {
                JSONObject word = result.getJSONObject(i);
                long start = baseMs + (long) (word.getDouble("start") * 1000);
                long end = baseMs + (long) (word.getDouble("end") * 1000);
                writer.write(start + " " + end + " " + word.getString("word") + "\n");
            }
        } catch (JSONException e) {
            Log.e(TAG, "Unexpected recognizer output", e);
        }
    }

    private void updateProgress(FeedMedia media, long positionUs, long durationUs) {
        int progress = durationUs > 0 ? (int) Math.min(100, positionUs * 100 / durationUs) : 0;
        if (!foreground || progress == lastProgress) {
            return;
        }
        lastProgress = progress;
        setForegroundAsync(createForegroundInfo(media.getEpisodeTitle(), progress));
    }

    private ForegroundInfo createForegroundInfo(@Nullable String episodeTitle, int progress) {
        Context context = getApplicationContext();
        Notification notification = new NotificationCompat.Builder(context, NotificationUtils.CHANNEL_ID_DOWNLOADING)
                .setContentTitle(context.getString(R.string.profanity_notification_title))
                .setContentText(episodeTitle)
                .setProgress(100, progress, episodeTitle == null)
                .setOngoing(true)
                .setWhen(0)
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setSmallIcon(R.drawable.ic_notification_sync)
                .build();
        if (Build.VERSION.SDK_INT >= 29) {
            return new ForegroundInfo(R.id.notification_profanity, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC);
        }
        return new ForegroundInfo(R.id.notification_profanity, notification);
    }
}
