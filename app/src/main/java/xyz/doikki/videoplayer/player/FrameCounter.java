package xyz.doikki.videoplayer.player;

final class FrameCounter {
    private FrameCounter() {}

    static String format(Object value) {
        if (!(value instanceof Integer) && !(value instanceof Long)) return "unavailable";
        long count = ((Number) value).longValue();
        return count < 0 ? "unavailable" : Long.toString(count);
    }
}
