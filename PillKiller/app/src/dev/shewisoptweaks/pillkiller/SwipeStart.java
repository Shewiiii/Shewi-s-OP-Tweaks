package dev.shewisoptweaks.pillkiller;

record SwipeStart(long downTime, int pointer, float x, float y, float slop) {
    boolean matches(long eventDownTime, int eventPointer) {
        return downTime == eventDownTime && pointer == eventPointer;
    }

    boolean isDownward(float endX, float endY) {
        float distance = endY - y;
        return distance >= slop && distance > Math.abs(endX - x) * 1.25f;
    }
}
