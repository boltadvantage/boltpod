package de.danoeh.antennapod.profanity;

import android.content.Context;
import android.content.SharedPreferences;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.preference.PreferenceManager;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Stores the word timings that were recognized for downloaded episodes
 * and converts them to the time ranges that should be muted.
 */
public class ProfanityStore {
    public static final String PREF_ENABLED = "prefProfanityFilter";
    public static final String PREF_WORDS = "prefProfanityWords";
    static final String CHECKPOINT_PREFIX = "#pos ";
    private static final long PADDING_BEFORE_MS = 120;
    private static final long PADDING_AFTER_MS = 80;

    private ProfanityStore() {
    }

    public static boolean isEnabled(@NonNull Context context) {
        return PreferenceManager.getDefaultSharedPreferences(context).getBoolean(PREF_ENABLED, true);
    }

    @NonNull
    static File getDirectory(@NonNull Context context) {
        File dir = new File(context.getFilesDir(), "profanity");
        dir.mkdirs();
        return dir;
    }

    @NonNull
    public static File getWordsFile(@NonNull Context context, long mediaId) {
        return new File(getDirectory(context), mediaId + ".words");
    }

    @NonNull
    static File getPartFile(@NonNull Context context, long mediaId) {
        return new File(getDirectory(context), mediaId + ".part");
    }

    @NonNull
    static File getFailedFile(@NonNull Context context, long mediaId) {
        return new File(getDirectory(context), mediaId + ".failed");
    }

    public static boolean isProcessed(@NonNull Context context, long mediaId) {
        return isEnabled(context) && getWordsFile(context, mediaId).exists();
    }

    public static void delete(@NonNull Context context, long mediaId) {
        getWordsFile(context, mediaId).delete();
        getFailedFile(context, mediaId).delete();
        getPartFile(context, mediaId).delete();
    }

    @NonNull
    private static Pattern buildPattern(@NonNull Context context) {
        SharedPreferences prefs = PreferenceManager.getDefaultSharedPreferences(context);
        String words = prefs.getString(PREF_WORDS, null);
        if (words == null) {
            words = context.getString(R.string.profanity_default_words);
        }
        StringBuilder regex = new StringBuilder();
        for (String entry : words.toLowerCase(Locale.ROOT).split("[,\\s]+")) {
            if (entry.replace("*", "").isEmpty()) {
                continue;
            }
            if (regex.length() > 0) {
                regex.append('|');
            }
            for (String literal : entry.split("\\*", -1)) {
                if (!literal.isEmpty()) {
                    regex.append(Pattern.quote(literal));
                }
                regex.append(".*");
            }
            regex.setLength(regex.length() - 2);
        }
        if (regex.length() == 0) {
            return Pattern.compile("(?!)");
        }
        return Pattern.compile(regex.toString());
    }

    /**
     * Returns the time ranges to mute as [start0, end0, start1, end1, ...] in milliseconds, sorted by time.
     * Returns null if the episode has not been processed yet or if the filter is disabled.
     */
    @Nullable
    public static long[] loadMuteRanges(@NonNull Context context, long mediaId) {
        if (!isEnabled(context)) {
            return null;
        }
        File file = getWordsFile(context, mediaId);
        if (!file.exists()) {
            return null;
        }
        Pattern pattern = buildPattern(context);
        List<long[]> ranges = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                if (line.startsWith("#")) {
                    continue;
                }
                String[] parts = line.split(" ", 3);
                if (parts.length < 3 || !pattern.matcher(parts[2]).matches()) {
                    continue;
                }
                long start = Math.max(0, Long.parseLong(parts[0]) - PADDING_BEFORE_MS);
                long end = Long.parseLong(parts[1]) + PADDING_AFTER_MS;
                ranges.add(new long[] {start, end});
            }
        } catch (IOException | NumberFormatException e) {
            return null;
        }
        Collections.sort(ranges, (a, b) -> Long.compare(a[0], b[0]));
        List<long[]> merged = new ArrayList<>();
        for (long[] range : ranges) {
            if (!merged.isEmpty() && range[0] <= merged.get(merged.size() - 1)[1]) {
                long[] last = merged.get(merged.size() - 1);
                last[1] = Math.max(last[1], range[1]);
            } else {
                merged.add(range);
            }
        }
        long[] result = new long[merged.size() * 2];
        for (int i = 0; i < merged.size(); i++) {
            result[2 * i] = merged.get(i)[0];
            result[2 * i + 1] = merged.get(i)[1];
        }
        return result;
    }
}
