package de.danoeh.antennapod.profanity;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Posted as a sticky event while downloaded episodes are searched for unwanted words.
 */
public class ProfanityProgressEvent {
    private static final Map<Long, Integer> ACTIVE = new ConcurrentHashMap<>();
    public final boolean running;
    public final int done;
    public final int total;
    public final int percent;

    public ProfanityProgressEvent(boolean running, int done, int total, int percent) {
        this.running = running;
        this.done = done;
        this.total = total;
        this.percent = percent;
    }

    /**
     * Returns how much of the episode has been searched, or -1 if it is not being searched right now.
     */
    public static int getPercent(long mediaId) {
        Integer percent = ACTIVE.get(mediaId);
        return percent == null ? -1 : percent;
    }

    static Map<Long, Integer> getActive() {
        return ACTIVE;
    }
}
