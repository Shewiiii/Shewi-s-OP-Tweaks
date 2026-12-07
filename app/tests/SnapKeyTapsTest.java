package dev.shewisoptweaks;

public final class SnapKeyTapsTest {
    public static void main(String[] args) {
        var taps = new SnapKeyTaps();
        require(!taps.press(10) && taps.release(20, false) == SnapKeyTaps.Result.SINGLE,
                "Without a double-press action, a single press should finish on release");
        require(!taps.finishSingle(), "An immediate single press should not run again");

        taps.press(100);
        require(taps.release(110, true) == SnapKeyTaps.Result.WAIT, "The first release should wait");
        require(taps.press(350), "A second down inside the window should claim the pending single");
        require(!taps.finishSingle(), "A held second press should block the single action");
        require(taps.release(410, true) == SnapKeyTaps.Result.DOUBLE,
                "A second short press should complete the double even after the initial deadline");
        require(!taps.finishSingle(), "The single press should not run after a double press");

        taps.press(500);
        taps.release(510, true);
        require(taps.finishSingle(), "The timeout should finish an unpaired press");
        require(!taps.finishSingle(), "The timeout should only finish the press once");

        taps.press(900);
        taps.release(910, true);
        taps.press(1000);
        taps.reset();
        require(!taps.finishSingle(), "A native hold should discard the pending single press");
        require(!taps.press(1100), "A press after a hold should start a fresh sequence");

        System.out.println("Snap Key timing tests passed");
    }

    private static void require(boolean valid, String message) {
        if (!valid) {
            throw new AssertionError(message);
        }
    }
}
