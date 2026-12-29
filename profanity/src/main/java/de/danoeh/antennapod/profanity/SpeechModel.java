package de.danoeh.antennapod.profanity;

import android.content.Context;
import androidx.annotation.NonNull;
import de.danoeh.antennapod.net.common.AntennapodHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.vosk.Model;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/**
 * Downloads the speech recognition model on first use and opens it.
 */
class SpeechModel {
    private static final String MODEL_NAME = "vosk-model-small-en-us-0.15";
    private static final String MODEL_URL = "https://alphacephei.com/vosk/models/" + MODEL_NAME + ".zip";

    private SpeechModel() {
    }

    @NonNull
    static Model open(@NonNull Context context) throws IOException {
        File baseDir = new File(context.getFilesDir(), "vosk");
        File modelDir = new File(baseDir, MODEL_NAME);
        if (!modelDir.exists()) {
            download(baseDir, modelDir);
        }
        return new Model(modelDir.getAbsolutePath());
    }

    private static void download(File baseDir, File modelDir) throws IOException {
        File tempDir = new File(baseDir, "download");
        deleteRecursively(tempDir);
        if (!tempDir.mkdirs()) {
            throw new IOException("Unable to create " + tempDir);
        }
        String tempPath = tempDir.getCanonicalPath() + File.separator;
        Request request = new Request.Builder().url(MODEL_URL).build();
        try (Response response = AntennapodHttpClient.getHttpClient().newCall(request).execute()) {
            ResponseBody body = response.body();
            if (!response.isSuccessful() || body == null) {
                throw new IOException("Unable to download speech model: " + response.code());
            }
            try (InputStream stream = body.byteStream(); ZipInputStream zip = new ZipInputStream(stream)) {
                byte[] buffer = new byte[65536];
                ZipEntry entry;
                while ((entry = zip.getNextEntry()) != null) {
                    File target = new File(tempDir, entry.getName());
                    if (!target.getCanonicalPath().startsWith(tempPath)) {
                        throw new IOException("Invalid entry in speech model: " + entry.getName());
                    }
                    if (entry.isDirectory()) {
                        target.mkdirs();
                        continue;
                    }
                    File parent = target.getParentFile();
                    if (parent != null) {
                        parent.mkdirs();
                    }
                    try (OutputStream out = new FileOutputStream(target)) {
                        int count;
                        while ((count = zip.read(buffer)) != -1) {
                            out.write(buffer, 0, count);
                        }
                    }
                }
            }
        }
        File extracted = new File(tempDir, MODEL_NAME);
        if (!extracted.isDirectory() || !extracted.renameTo(modelDir)) {
            throw new IOException("Speech model has an unexpected layout");
        }
        deleteRecursively(tempDir);
    }

    private static void deleteRecursively(File file) {
        File[] children = file.listFiles();
        if (children != null) {
            for (File child : children) {
                deleteRecursively(child);
            }
        }
        file.delete();
    }
}
