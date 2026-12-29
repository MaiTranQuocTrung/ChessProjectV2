package ChessEngine;

import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.move.Move;

import java.util.concurrent.TimeUnit;

/** One clock per root search. Only completed iterations can trigger a soft stop. */
public class SearchManager {
    private static final int MOVE_OVERHEAD_MS = 50;
    private static final int MAX_MOVE_MS = 20_000;
    private static final int DEFAULT_MOVES = 26;

    private final long startNanos = System.nanoTime();
    private final long hardLimitNanos;
    private final long targetNanos;
    private Move previousMove;
    private int previousScore;
    private int stableDepths;

    // Fixed-duration callers and UCI movetime have no adaptive target.
    public SearchManager(long timeLimitMillis) {
        this(0, timeLimitMillis);
    }

    private SearchManager(long targetMillis, long hardMillis) {
        targetNanos = TimeUnit.MILLISECONDS.toNanos(targetMillis);
        hardLimitNanos = TimeUnit.MILLISECONDS.toNanos(Math.max(0, hardMillis));
    }

    static SearchManager fromUci(Side side, String command) {
        String clock = side == Side.WHITE ? "wtime" : "btime";
        String increment = side == Side.WHITE ? "winc" : "binc";
        long remaining = 10_000, inc = 0, moves = DEFAULT_MOVES;
        String[] tokens = command.trim().split("\\s+");
        for (int i = 1; i + 1 < tokens.length; i++) {
            String key = tokens[i];
            if (key.equals(clock)) {
                remaining = Math.max(0, Long.parseLong(tokens[++i]));
            } else if (key.equals(increment)) {
                inc = Math.max(0, Long.parseLong(tokens[++i]));
            } else if (key.equals("movestogo")) {
                long count = Long.parseLong(tokens[++i]);
                if (count > 0) moves = Math.min(count, DEFAULT_MOVES);
            } else if (key.equals("movetime")) {
                return new SearchManager(Long.parseLong(tokens[++i]));
            }
        }

        // Increment is credited after the move. Never borrow it for the hard limit.
        long available = Math.max(0, remaining - MOVE_OVERHEAD_MS);
        if (available == 0) return new SearchManager(0);
        long cap = Math.min(MAX_MOVE_MS, available);
        if (moves == 1) return new SearchManager(cap, cap);

        // Plan over a rolling horizon, shortened near a time control.
        long target = Math.min(cap, (long) (available / (double) moves + 0.85 * inc));
        target = Math.max(1, target);
        long hard = Math.min(cap, Math.min(4 * target, Math.max(1, available / Math.min(moves, 3))));
        return new SearchManager(Math.min(target, hard), hard);
    }

    public boolean shouldCancel() {
        return System.nanoTime() - startNanos >= hardLimitNanos;
    }

    boolean finishIteration(Move move, int score) {
        if (shouldCancel()) return true;
        if (targetNanos == 0) return false;
        if (Math.abs(score) >= Helper.MATE_BOUND) return true;

        // Successive depths grow rapidly. Start the next one only while there
        // is enough budget, spending more after a move change or a score drop.
        boolean changed = previousMove != null && !previousMove.equals(move);
        stableDepths = changed || previousMove == null ? 0 : stableDepths + 1;
        double factor = changed ? 1.05 : 0.75 - 0.09 * Math.min(4, stableDepths);
        if (previousMove != null) {
            factor += Math.clamp((previousScore - score) / 120.0, 0.0, 0.55);
        }
        previousMove = move;
        previousScore = score;
        return System.nanoTime() - startNanos >= targetNanos * factor;
    }
}
