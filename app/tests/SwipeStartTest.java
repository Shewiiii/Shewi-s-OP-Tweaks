package dev.shewisoptweaks.capsulekiller;

public final class SwipeStartTest {
    public static void main(String[] args) {
        var start = new SwipeStart(100, 4, 200, 400, 16);
        check(start.matches(100, 4), "same touch stream");
        check(!start.matches(110, 4), "new touch stream");
        check(!start.matches(100, 5), "different pointer");
        check(start.isDownward(202, 416, start.slop()), "short downward swipe");
        check(start.isDownward(218, 436, start.slop()), "downward swipe with horizontal drift");
        check(!start.isDownward(200, 415, start.slop()), "movement below touch slop");
        check(!start.isDownward(200, 420, 32), "ambiguous motion uses larger touch slop");
        check(!start.isDownward(200, 380, start.slop()), "upward swipe");
        check(!start.isDownward(230, 430, start.slop()), "diagonal swipe");
        check(!start.isDownward(250, 400, start.slop()), "horizontal swipe");
        check(start.releaseVelocity(565, 190) > 1800f, "a short flick can pop without a move event");
        check(start.releaseVelocity(565, 1450) < 125f, "the same distance at low speed stays slow");
        check(start.releaseVelocity(400, 100) == 0f, "a zero-duration event has no velocity");
        System.out.println("Capsule Killer swipe tests passed");
    }

    private static void check(boolean passed, String test) {
        if (!passed) {
            throw new AssertionError(test);
        }
    }
}
