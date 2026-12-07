package dev.shewisoptweaks;

final class SnapKeyTaps {
    static final int DOUBLE_PRESS_MS = 250;

    enum Result {
        SINGLE, DOUBLE, WAIT
    }

    private long deadline;
    private boolean secondDown;

    boolean press(long time) {
        secondDown = deadline != 0 && time <= deadline;
        return secondDown;
    }

    Result release(long time, boolean hasDoubleAction) {
        if (secondDown) {
            reset();
            return Result.DOUBLE;
        }
        if (!hasDoubleAction) {
            return Result.SINGLE;
        }

        deadline = time + DOUBLE_PRESS_MS;
        return Result.WAIT;
    }

    boolean finishSingle() {
        if (deadline == 0 || secondDown) {
            return false;
        }
        reset();
        return true;
    }

    void reset() {
        deadline = 0;
        secondDown = false;
    }
}
