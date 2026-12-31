package ChessEngine;
import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.PieceType;
import com.github.bhlangonijr.chesslib.move.Move;
import java.util.List;

import static ChessEngine.Helper.MATE_BOUND;
import static ChessEngine.Helper.MATE_SCORE;

/*
Search:
- Alpha beta pruning
- Transposition table (move ordering + reuse positions)
- Q search
- Check search extension
- LMR
- History Heuristics
- MVV-LVA sorted moves
- 2 Killer moves
- Iterative deepening (time constraint + move ordering)
- Null move pruning
- Aspiration Window
- Reverse Futility Pruning
- Futility Pruning
- PVS
Evaluation:
- NNUE (768 -> 1024)x2 -> 1 trained on Stockfish evaluations of Lichess positions (NNUEEval)
- Accumulators updated incrementally from the previous ply (2 to 4 weight rows per move)
 */

public class Engine{
    // Classes for eval, move ordering, TT
    private final Helper boardHelper = new Helper();
    private final NNUEEval nnueEval = new NNUEEval();
    // Approx 1GB TT
    private final TranspositionTable TT = new TranspositionTable(1024);
    // Bound repeated check sequences to leave time for alternative defenses.
    private static final int MAX_CHECK_EXTENSIONS = 4;
    // Search debug info
    int TOTAL_PRUNES;
    int TOTAL_NODES;
    //private final int[] evalStack = new int[128];
    // PV line info
    private final Move[][] pv = new Move[128][128];
    private final int[] pvLength = new int[128];

    public static class MinimaxInfo{
        public int state_value;
        public Move move;
        public int depth;

        public MinimaxInfo(int state_value, Move move) {
            this(state_value, move, 0);
        }

        public MinimaxInfo(int state_value, Move move, int depth) {
            this.state_value = state_value;
            this.move = move;
            this.depth = depth;
        }
    }

    public void newGame(){
        boardHelper.clearHistory();
        boardHelper.clearKillers();
        TT.clear();
    }

    public MinimaxInfo Think(Board board, long searchTime) {
        return Think(board, new SearchManager(searchTime));
    }

    MinimaxInfo Think(Board board, SearchManager timeManager) {
        int depth = 1;
        MinimaxInfo bestChoice = null;
        // An expired first iteration must still produce a legal move. Terminal
        // positions have no move and must never enter the aspiration retry loop.
        List<Move> rootMoves = board.legalMoves();
        if (rootMoves.isEmpty()) {
            return new MinimaxInfo(board.isKingAttacked() ? -MATE_SCORE : 0, null);
        }
        if (rootMoves.size() == 1 || timeManager.shouldCancel()) {
            return new MinimaxInfo(0, rootMoves.get(0));
        }
        boardHelper.iterativeDeepeningMove(null);
        // Root accumulators, every move searched from here updates them incrementally
        nnueEval.reset(board);

        if (TT.getCapacity() >= 100) {
            TT.clear();
        }

        while (depth <= 64) {
            TOTAL_NODES = 0;
            long startNanos = System.nanoTime();
            int aspirationWindow = 35;
            int alpha = bestChoice != null ? bestChoice.state_value - aspirationWindow : -MATE_SCORE;
            int beta  = bestChoice != null ? bestChoice.state_value + aspirationWindow :  MATE_SCORE;
            MinimaxInfo currChoice;

            while (true) {
                currChoice = Search(board, alpha, beta, depth, 0, timeManager, 0);
                int score = currChoice.state_value;

                if (currChoice.move == null && timeManager.shouldCancel()) break;

                // if in the window search is completed as expected
                if (alpha < score && score < beta) {
                    break;
                }
                // position is worse than the window, change lower bound
                if (score <= alpha) {
                    alpha = (score <= -MATE_BOUND || aspirationWindow >= 400) ? -MATE_SCORE : score - aspirationWindow;
                }
                // position is better than the window, change upper bound
                else {
                    //record the move if it's a mate in beta cutoff if it's not a mate, no matter how good it is don't
                    if (currChoice.move != null && score >= MATE_BOUND){
                        bestChoice = currChoice;
                    }
                    beta = (score >= MATE_BOUND || aspirationWindow >= 400) ? MATE_SCORE : score + aspirationWindow;
                }
                aspirationWindow *= 2;
            }

            long timeElapsed = (System.nanoTime() - startNanos) / 1_000_000;
            long nps = (long)(TOTAL_NODES / Math.max(timeElapsed / 1000.0, 0.001));

            // Principal variation of the search that just finished, read from the PV table
            StringBuilder pvLine = new StringBuilder();
            for (int i = 0; i < pvLength[0]; i++) {
                pvLine.append(pv[0][i]).append(' ');
            }

            System.err.printf("Depth: %-2d | Time: %-5d | NPS: %-7d | Eval: %6.2f | Result Depth: %-2d | Line: %s%n",
                    depth,
                    timeElapsed,
                    nps,
                    (float)currChoice.state_value/100,
                    currChoice.depth,
                    pvLine
            );

            if (currChoice.move != null) {
                bestChoice = currChoice;
                boardHelper.iterativeDeepeningMove(bestChoice.move);
            }

            if (currChoice.move == null || timeManager.finishIteration(currChoice.move, currChoice.state_value)) {
                break;
            }

            depth++;
        }
        return bestChoice != null ? bestChoice : new MinimaxInfo(0, rootMoves.get(0));
    }

    // Stand pat is only possible outside check with at least one legal move.
    private int QSearch(Board board, int alpha, int beta, int ply, SearchManager timeManager) {
        TOTAL_NODES++;
        if (timeManager.shouldCancel()) return 0;
        boolean inCheck = board.isKingAttacked();
        if (Helper.isRuleDraw(board)) {
            return inCheck && board.isMated() ? -MATE_SCORE + ply : 0;
        }

        int bestValue = -MATE_SCORE + ply;
        if (!inCheck) {
            if (!Helper.hasLegalMove(board)) return 0;
            bestValue = nnueEval.positionalEvaluation(board);
            if (bestValue >= beta) {
                TOTAL_PRUNES++;
                return bestValue;
            }
            alpha = Math.max(alpha, bestValue);
        }

        // A checked side must search every evasion. No legal evasion leaves the mate score.
        for (Move move : boardHelper.generateMoves(board, TT, ply, !inCheck)) {
            if (!board.isMoveLegal(move, true)) continue;
            nnueEval.doMove(board, move);
            int score = -QSearch(board, -beta, -alpha, ply + 1, timeManager);
            nnueEval.undoMove(board);
            if (timeManager.shouldCancel()) return 0;
            if (score >= beta) {
                TOTAL_PRUNES++;
                return score;
            }
            bestValue = Math.max(bestValue, score);
            alpha = Math.max(alpha, score);
        }
        return bestValue;
    }

    private MinimaxInfo Search(Board board, int alpha, int beta, int depth, int ply, SearchManager timeManager, int numExtension) {
        TOTAL_NODES++;
        // Empty PV for this node: must happen before any return so the parent never reads a stale line
        pvLength[ply] = ply;

        if (depth <= 0) {
            int score = QSearch(board, alpha, beta, ply, timeManager);
            return new MinimaxInfo(score, null);
        }

        // Time management check
        if (timeManager.shouldCancel()) {
            return new MinimaxInfo(0, null);
        }

        boolean isKingAttacked = board.isKingAttacked();
        if (ply > 0 && Helper.isRuleDraw(board)) {
            // A mating move on the hundredth halfmove still wins.
            int score = isKingAttacked && board.isMated() ? -MATE_SCORE + ply : 0;
            return new MinimaxInfo(score, null);
        }
        if (!isKingAttacked && !Helper.hasLegalMove(board)) {
            return new MinimaxInfo(0, null);
        }

        // The position key omits the halfmove clock. If the fifty-move rule
        // is within reach, a cached move can still order moves but its score
        // cannot be shared between different clocks.
        boolean clockSensitive = Helper.isClockSensitive(board, depth, MAX_CHECK_EXTENSIONS - numExtension);
        // null window condition
        boolean cutProbe = ply > 0 && beta == alpha + 1;
        // Transposition table lookup
        TranspositionTable.Entry entry = TT.getEntry(board.getZobristKey());
        // Add pv node condition
        if (!clockSensitive && entry != null && entry.depth >= depth && cutProbe) {
            int entryValue = Helper.scoreFromTT(entry.value, ply);
            Move entryMove = entry.move;
            int entryDepth = entry.depth;
            // Adjust the bestValue based on the flag
            if (entry.flag == FLAG.EXACT) {
                return new MinimaxInfo(entryValue, entryMove, entryDepth);
            } else if (entry.flag == FLAG.LOWER && entryValue >= beta) {
                return new MinimaxInfo(entryValue, entryMove, entryDepth);
            } else if (entry.flag == FLAG.UPPER && entryValue <= alpha) {
                return new MinimaxInfo(entryValue, entryMove, entryDepth);
            }
        }

        // Internal Iterative Reduction:
        // Just reduce depth if no move is found in TT, probably a bad branch
        if(depth >= 5 && !isKingAttacked && (entry == null || entry.move == null)){
            depth--;
        }
        // Evaluated once, shared by reverse futility pruning and null move pruning
        int staticEval = nnueEval.positionalEvaluation(board);

        /*// is the position improving:
        evalStack[ply] = isKingAttacked ? Integer.MIN_VALUE : staticEval;
        boolean improving = !isKingAttacked && ply >= 2
                && evalStack[ply - 2] != Integer.MIN_VALUE
                && staticEval > evalStack[ply - 2];

         */
        // A full window needs a searched score. Static and null-move
        // bounds are only used to answer a zero-window cutoff probe.
        //Reverse Futility Pruning
        int futilityMargin = 150 * depth;
        //If your score is so good you can take a big hit and still get the beta cutoff (exclusive), no need to search deeper
        //Only apply when we are at a relatively lower depths, at deeper depths there are more tactical nuances
        // Static margins cannot account for a draw forced by the halfmove clock.
        if (cutProbe && !clockSensitive && depth < 6 && staticEval - futilityMargin > beta
                && !isKingAttacked && Math.abs(beta) < MATE_BOUND){
            return new MinimaxInfo(staticEval,null);
        }

        // Futility pruning: Your score is so bad that it has no chance of improving alpha
        /*
            futility when:
            - not in check
            - depth <= 3 (near leaf)
            - not in mate sequence
            - the score + margin can't raise alpha
            - null window move
         */
        boolean isFutile = !clockSensitive && !isKingAttacked && depth <= 3
                && Math.abs(alpha) < MATE_BOUND
                && staticEval + 100 + 100 * depth <= alpha && beta - alpha == 1;

        //Null move pruning
        // If you skip a turn and still manage to obtain a beta cutoff then we don't need to search further
        if (cutProbe && depth > 2 && beta <= staticEval && !isKingAttacked
                && !clockSensitive && Math.abs(beta) < MATE_BOUND
                && boardHelper.nullMovePruning(board)){
            // stockfish style reduction
            int R = 3 + depth / 4 + Math.min((staticEval - beta) / 200, 3);
            nnueEval.doNullMove(board);
            // chesslib counts a pass as a reversible halfmove. Keep repetition
            // detection inside this hypothetical line. Undo restores the clock.
            board.setHalfMoveCounter(0);
            MinimaxInfo childInfo = Search(board, -beta, -(beta - 1), depth - 1 - R, ply + 1, timeManager, numExtension);
            int score = -childInfo.state_value;
            nnueEval.undoMove(board);
            if (timeManager.shouldCancel()) return new MinimaxInfo(0, null);
            // Beta cutoff, return the score immediately
            if (score >= beta){
                return new MinimaxInfo(score >= MATE_BOUND ? beta : score, null);
            }
        }

        // PVS search params
        int moveCounter = 0;
        int bestValue = -Integer.MAX_VALUE;
        Move bestMove = null;
        boolean anyLegal = false;
        int originalAlpha = alpha;

        // history heuristics quiet track
        Move[] quietsTried = new Move[64];
        int quietCount = 0;
        // capture hh
        Move[] capturesTried = new Move[64];
        int captureCount = 0;

        // Main search loop
        for (Move move : boardHelper.generateMoves(board, TT, ply, false)) {
            if (!board.isMoveLegal(move, true)) continue;
            anyLegal = true;
            // check move type
            boolean isCapture = boardHelper.isCapture(board, move);
            boolean isQuiet = !isCapture && move.getPromotion() == Piece.NONE;
            boolean isPawnMove = board.getPiece(move.getFrom()).getPieceType() == PieceType.PAWN;

            nnueEval.doMove(board, move);

            // is the move a checking one
            boolean givesCheck = board.isKingAttacked();

            //futility pruning
            if(isFutile && isQuiet && moveCounter > 0 && !givesCheck){
                nnueEval.undoMove(board);
                continue;
            }

            // Search each check evasion one ply deeper while the line has extensions left.
            /*
             Move extension:
             If our king is under attack extend the search by +1 depth but we shouldn't extend pass MAX_CHECK_EXTENSIONS ply because of time
             */
            int extension = numExtension < MAX_CHECK_EXTENSIONS && isKingAttacked ? 1 : 0;
            MinimaxInfo childInfo;
            int score;
            moveCounter++;
            /*
            Principle variation search:
            The idea is that our move ordering is so good is that most likely the best move will always be first.
            So search the first move at full window but narrow the window down for the other moves,
            but if we do find a better move (a move that raises the current alpha value) then we must research it at full window.
             */
            if(moveCounter <= 1){
                childInfo = Search(board, -beta, -alpha, depth - 1 + extension, ply + 1, timeManager, numExtension + extension);
                score = -childInfo.state_value;
            }
            //Else do a narrow search + LMR
            else{
                int reduction = 0;
                /*
                    Reduce when:
                    - depth >= 3
                    - Not in check
                    - Not pawn move
                    - Is quiet move
                    - Moves that does not give check
                    - Not PV node, so null window node

                 */
                if (depth >= 3 && !isKingAttacked && isQuiet && !isPawnMove
                        && !givesCheck && beta - alpha == 1){
                    reduction = boardHelper.lateMoveReduction(board.getSideToMove().flip(), move, ply, depth, moveCounter);
                }
                childInfo = Search(board, - alpha - 1, -alpha, depth - 1 + extension - reduction, ply + 1, timeManager, numExtension + extension);
                score = -childInfo.state_value;

                // safety for LMR, if better than our best move at this branch and reduction is still happening, stop that
                if (score > alpha && reduction > 0) {
                    childInfo = Search(board, -alpha - 1, -alpha, depth - 1 + extension, ply + 1, timeManager, numExtension + extension);
                    score = -childInfo.state_value;
                }
                //If it turns out we found a better move then do a full search
                // > alpha = better than our best in the current search branch
                // < beta = not good enough for a cutoff yet
                if (score > alpha && score < beta){
                    childInfo = Search(board, -beta, -alpha, depth - 1 + extension, ply + 1, timeManager, numExtension + extension);
                    score = -childInfo.state_value;
                }
            }
            nnueEval.undoMove(board);

            // If time is up return the best move found so far.
            if (timeManager.shouldCancel()) {
                return new MinimaxInfo(0,null);
            }

            if (score > bestValue) {
                bestValue = score;
                bestMove = move;

                // We found a new highest valued move in the position. Record it for future pruning
                if (score > alpha) {
                    alpha = score;
                    // PV: this move followed by the child's PV
                    pv[ply][ply] = move;
                    for (int i = ply + 1; i < pvLength[ply + 1]; i++) {
                        pv[ply][i] = pv[ply + 1][i];
                    }
                    pvLength[ply] = pvLength[ply + 1];
                }
            }
            // Beta cutoff, the tree is pruned, no further nodes will be explored
            if (score >= beta) {
                TOTAL_PRUNES++;
                if (isQuiet) {
                    boardHelper.recordCutoff(board, move, depth, ply, false, quietsTried, quietCount);
                } else if (isCapture) {
                    boardHelper.recordCutoff(board, move, depth, ply, true, capturesTried, captureCount);
                }
                break;
            }
            if (isQuiet && quietCount < quietsTried.length) {
                quietsTried[quietCount++] = move;
            }
            if (isCapture && captureCount < capturesTried.length) {
                capturesTried[captureCount++] = move;
            }
        }
        if (!anyLegal) {
            // if there is no more legal moves then either if check = mate, else stalemate
            return new MinimaxInfo(isKingAttacked ? -MATE_SCORE + ply : 0, null);
        }
        // Store position in transposition table
        FLAG flag;
        if (bestValue >= beta) {
            flag = FLAG.LOWER;
        } else if (bestValue > originalAlpha) {
            flag = FLAG.EXACT;
        } else {
            flag = FLAG.UPPER;
        }
        // Depth zero keeps the ordering move, but cannot satisfy a score probe
        // (depth zero enters quiescence before the table lookup).
        TT.store(board.getZobristKey(), clockSensitive ? 0 : depth, Helper.scoreToTT(bestValue, ply), flag, bestMove);
        return new MinimaxInfo(bestValue, bestMove, depth);
    }

    public static void main(String[] args){
        Board board = new Board();
        //board.loadFromFen("rn1k3r/1b1q1ppp/p2P4/2B2p2/8/1QNBR3/PP3PPP/2R3K1 w - - 1 0");
        Engine myEngine = new Engine();

        MinimaxInfo engine_choice;
        while (!board.isMated() && !board.isDraw() && !board.isStaleMate()){
            System.out.println(board);
            engine_choice = myEngine.Think(board, 10000);
            Move engineMove = engine_choice.move;
            int engine_state_value = engine_choice.state_value;
            board.doMove(engineMove);
            System.out.println("Engine move:" + engineMove + " State value:" + (float) engine_state_value / 100 + " Total prunes:" + myEngine.TOTAL_PRUNES + " Depth:" + engine_choice.depth);
        }
        System.out.println("Draw?:" + board.isDraw());
        System.out.println(board);
        System.out.println(board.getFen());
    }
}