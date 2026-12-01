package dev.shewisoptweaks.pillkiller;

record SwipeStart(long downTime, int pointer, float x, float y, float slop) {
    boolean matches(long eventDownTime, int eventPointer) {
        return downTime == eventDownTime && pointer == eventPointer;
    }

    boolean isDownward(float endX, float endY) {
        float distance = endY - y;
        return isBelowSlop(endY) && distance > Math.abs(endX - x) * 1.25f;
    }

    boolean isBelowSlop(float endY) {
        return endY - y >= slop;
    }

    int previewHeight(float endY, int collapsedHeight, int expandedHeight) {
        int growth = Math.round(Math.max(0f, endY - y - slop));
        return collapsedHeight + Math.min(growth, expandedHeight - collapsedHeight);
    }
}
