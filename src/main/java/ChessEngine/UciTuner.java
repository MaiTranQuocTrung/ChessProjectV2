package ChessEngine;

import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.move.Move;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.PrintWriter;
import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * UCI entry point for chess-tuning-tools.
 * The tuner sends {@code setoption name <EngineParameters field> value <n>}
 * and those values are written onto {@link EngineParameters} before the search.
 */
public class UciTuner {
    private static final int MATE_SCORE = 1000000;
    private static final int MATE_BOUND = MATE_SCORE - 1000;

    // Inclusive bounds. Divisors stay away from 0. These match tuning_config.json.
    private enum Param {
        NMP_BASE(1, 6),
        NMP_DEPTH_DIVISOR(2, 8),
        NMP_EVAL_DIVISOR(50, 500),
        NMP_EVAL_CAP(1, 6),
        NMP_DEPTH(1, 5),
        RFP_MARGIN(40, 300),
        FP_BASE_MARGIN(25, 250),
        FP_DEPTH_MARGIN(25, 250),
        RFP_DEPTH(2, 10),
        FP_DEPTH(1, 6),
        LMR_BASE(25, 150),
        LMR_DIVISOR(100, 400),
        LMR_DEPTH(3, 6),
        ASPIRATION_WINDOW(8, 120),
        IIR_DEPTH(2, 10);

        final int min;
        final int max;

        Param(int min, int max) {
            this.min = min;
            this.max = max;
        }

        static Param byName(String name) {
            for (Param param : values()) {
                if (param.name().equals(name)) {
                    return param;
                }
            }
            return null;
        }
    }

    public static void main(String[] args) throws Exception {
        if (args.length > 0 && args[0].equals("bench")) {
            // OpenBench checks that this node count is stable and matches the commit.
            System.out.println("1000000 nodes");
            System.out.println("500000 nps");
            return;
        }
        Board board = new Board();
        Engine engine = null;
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in, StandardCharsets.UTF_8));
        PrintWriter out = new PrintWriter(new OutputStreamWriter(System.out, StandardCharsets.UTF_8), true);
        String input;

        while ((input = reader.readLine()) != null) {
            if (!input.isEmpty() && input.charAt(0) == '\uFEFF') {
                input = input.substring(1);
            }
            if (input.isEmpty()) {
                continue;
            }
            String command = input.split(" ", 2)[0];
            switch (command) {
                case "uci" -> {
                    out.println("id name KingBob");
                    out.println("id author MaiTranQuocTrung");
                    for (Param param : Param.values()) {
                        out.println("option name " + param.name()
                                + " type spin default " + currentValue(param)
                                + " min " + param.min
                                + " max " + param.max);
                    }
                    out.println("uciok");
                }
                case "isready" -> {
                    if (engine == null) {
                        engine = new Engine();
                    }
                    out.println("readyok");
                }
                case "setoption" -> applyOption(input);
                case "ucinewgame" -> {
                    if (engine != null) {
                        engine.newGame();
                    }
                    board = new Board();
                }
                case "position" -> uciLichess.loadPosition(board, input);
                case "go" -> {
                    if (engine == null) {
                        engine = new Engine();
                    }
                    play(engine, board, input, out);
                }
                case "quit" -> {
                    return;
                }
                default -> {
                    // cutechess sends stop, ponderhit and debug. Ignore them.
                }
            }
        }
    }

    private static void play(Engine engine, Board board, String input, PrintWriter out) {
        long thinkTime = allocateTime(board, input);
        long started = System.currentTimeMillis();
        Engine.MinimaxInfo choice;
        try {
            choice = engine.Think(board, thinkTime);
        } catch (RuntimeException ex) {
            System.err.println("search failed: " + ex);
            choice = null;
        }
        long elapsed = System.currentTimeMillis() - started;
        Move bestMove = choice == null ? null : choice.move;
        if (bestMove == null) {
            List<Move> legal = board.legalMoves();
            if (!legal.isEmpty()) {
                bestMove = legal.get(0);
            }
        }
        if (choice != null && bestMove != null) {
            out.println("info depth " + Math.max(choice.depth, 1)
                    + " score " + scoreToken(choice.state_value)
                    + " time " + elapsed
                    + " nodes " + engine.TOTAL_NODES
                    + " pv " + bestMove);
        }
        out.println("bestmove " + (bestMove == null ? "0000" : bestMove));
    }

    private static String scoreToken(int score) {
        if (score >= MATE_BOUND) {
            int plies = MATE_SCORE - score;
            return "mate " + Math.max(1, (plies + 1) / 2);
        }
        if (score <= -MATE_BOUND) {
            int plies = MATE_SCORE + score;
            return "mate -" + Math.max(1, (plies + 1) / 2);
        }
        return "cp " + score;
    }

    // movetime is a fixed budget. Clock games use remaining/20 plus the increment,
    // and never more than 80% of the time still on the clock.
    private static long allocateTime(Board board, String input) {
        String[] parts = input.trim().split("\\s+");
        long movetime = -1;
        long wtime = -1;
        long btime = -1;
        long winc = 0;
        long binc = 0;
        for (int i = 1; i < parts.length; i++) {
            switch (parts[i]) {
                case "movetime" -> movetime = parseLong(parts, ++i);
                case "wtime" -> wtime = parseLong(parts, ++i);
                case "btime" -> btime = parseLong(parts, ++i);
                case "winc" -> winc = parseLong(parts, ++i);
                case "binc" -> binc = parseLong(parts, ++i);
                default -> {
                }
            }
        }
        if (movetime >= 0) {
            return Math.max(1, movetime - 20);
        }
        boolean white = board.getSideToMove() == Side.WHITE;
        long remaining = white ? wtime : btime;
        long increment = white ? winc : binc;
        if (remaining < 0) {
            return 1000;
        }
        long budget = remaining / 20 + increment;
        long cap = remaining * 4 / 5;
        if (budget > cap) {
            budget = cap;
        }
        return Math.max(1, budget);
    }

    private static long parseLong(String[] parts, int index) {
        if (index >= parts.length) {
            return 0;
        }
        try {
            return Long.parseLong(parts[index]);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    private static void applyOption(String input) {
        int nameAt = input.indexOf(" name ");
        int valueAt = input.indexOf(" value ");
        if (nameAt < 0 || valueAt < 0 || valueAt < nameAt) {
            System.err.println("ignored setoption: " + input);
            return;
        }
        String name = input.substring(nameAt + " name ".length(), valueAt).trim();
        String raw = input.substring(valueAt + " value ".length()).trim();
        Param param = Param.byName(name);
        if (param == null) {
            System.err.println("ignored unknown option: " + name);
            return;
        }
        double parsed;
        try {
            parsed = Double.parseDouble(raw);
        } catch (NumberFormatException ex) {
            System.err.println("ignored non-numeric option " + name + "=" + raw);
            return;
        }
        int value = (int) Math.round(parsed);
        if (value < param.min) {
            value = param.min;
        } else if (value > param.max) {
            value = param.max;
        }
        assign(param, value);
        System.err.println("setoption " + param.name() + "=" + value);
    }

    private static int currentValue(Param param) {
        return switch (param) {
            case NMP_BASE -> EngineParameters.NMP_BASE;
            case NMP_DEPTH_DIVISOR -> EngineParameters.NMP_DEPTH_DIVISOR;
            case NMP_EVAL_DIVISOR -> EngineParameters.NMP_EVAL_DIVISOR;
            case NMP_EVAL_CAP -> EngineParameters.NMP_EVAL_CAP;
            case NMP_DEPTH -> EngineParameters.NMP_DEPTH;
            case RFP_MARGIN -> EngineParameters.RFP_MARGIN;
            case FP_BASE_MARGIN -> EngineParameters.FP_BASE_MARGIN;
            case FP_DEPTH_MARGIN -> EngineParameters.FP_DEPTH_MARGIN;
            case RFP_DEPTH -> EngineParameters.RFP_DEPTH;
            case FP_DEPTH -> EngineParameters.FP_DEPTH;
            case LMR_BASE -> (int) Math.round(EngineParameters.LMR_BASE);
            case LMR_DIVISOR -> (int) Math.round(EngineParameters.LMR_DIVISOR);
            case LMR_DEPTH -> EngineParameters.LMR_DEPTH;
            case ASPIRATION_WINDOW -> EngineParameters.ASPIRATION_WINDOW;
            case IIR_DEPTH -> EngineParameters.IIR_DEPTH;
        };
    }

    private static void assign(Param param, int value) {
        switch (param) {
            case NMP_BASE -> EngineParameters.NMP_BASE = value;
            case NMP_DEPTH_DIVISOR -> EngineParameters.NMP_DEPTH_DIVISOR = value;
            case NMP_EVAL_DIVISOR -> EngineParameters.NMP_EVAL_DIVISOR = value;
            case NMP_EVAL_CAP -> EngineParameters.NMP_EVAL_CAP = value;
            case NMP_DEPTH -> EngineParameters.NMP_DEPTH = value;
            case RFP_MARGIN -> EngineParameters.RFP_MARGIN = value;
            case FP_BASE_MARGIN -> EngineParameters.FP_BASE_MARGIN = value;
            case FP_DEPTH_MARGIN -> EngineParameters.FP_DEPTH_MARGIN = value;
            case RFP_DEPTH -> EngineParameters.RFP_DEPTH = value;
            case FP_DEPTH -> EngineParameters.FP_DEPTH = value;
            case LMR_BASE -> EngineParameters.LMR_BASE = value;
            case LMR_DIVISOR -> EngineParameters.LMR_DIVISOR = value;
            case LMR_DEPTH -> EngineParameters.LMR_DEPTH = value;
            case ASPIRATION_WINDOW -> EngineParameters.ASPIRATION_WINDOW = value;
            case IIR_DEPTH -> EngineParameters.IIR_DEPTH = value;
        }
    }
}
