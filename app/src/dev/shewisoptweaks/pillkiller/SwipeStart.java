package dev.shewisoptweaks.capsulekiller;

record SwipeStart(long downTime, int pointer, float x, float y, float slop) {
    boolean matches(long eventDownTime, int eventPointer) {
        return downTime == eventDownTime && pointer == eventPointer;
    }

    boolean isDownward(float endX, float endY, float touchSlop) {
        float distance = endY - y;
        return distance >= touchSlop && distance > Math.abs(endX - x);
    }

    float releaseVelocity(float endY, long eventTime) {
        long elapsed = eventTime - downTime;
        return elapsed > 0 ? (endY - y) * 1000f / elapsed : 0f;
    }
}
