package dev.shewisoptweaks.pillkiller;

public final class SwipeStartTest {
    public static void main(String[] args) {
        var start = new SwipeStart(100, 4, 200, 400, 16);
        check(start.matches(100, 4), "same touch stream");
        check(!start.matches(110, 4), "new touch stream");
        check(!start.matches(100, 5), "different pointer");
        check(start.isDownward(202, 416), "short downward swipe");
        check(start.isDownward(218, 436), "downward swipe with horizontal drift");
        check(!start.isDownward(200, 415), "movement below touch slop");
        check(!start.isDownward(200, 380), "upward swipe");
        check(!start.isDownward(230, 430), "diagonal swipe");
        check(!start.isDownward(250, 400), "horizontal swipe");
        System.out.println("Pill Killer swipe tests passed");
    }

    private static void check(boolean passed, String test) {
        if (!passed) {
            throw new AssertionError(test);
        }
    }
}
