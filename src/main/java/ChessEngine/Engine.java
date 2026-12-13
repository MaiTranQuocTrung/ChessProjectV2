package ChessEngine;
import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Piece;
import com.github.bhlangonijr.chesslib.PieceType;
import com.github.bhlangonijr.chesslib.move.Move;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import static ChessEngine.EngineParameters.*;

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
    private static final int MATE_SCORE = 1000000;
    // Scores this close to MATE_SCORE are mates, the difference being the number of plies
    private static final int MATE_BOUND = MATE_SCORE - 1000;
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
        int depth = 1;
        MinimaxInfo bestChoice = null;
        SearchManager timeManager = new SearchManager(searchTime);
        // Root accumulators, every move searched from here updates them incrementally
        nnueEval.reset(board);

        if (TT.getCapacity() >= 100) {
            TT.clear();
        }

        while (depth <= 64) {
            TOTAL_NODES = 0;
            Instant starts = Instant.now();
            int aspirationWindow = ASPIRATION_WINDOW;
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

                if (score <= alpha) {
                    alpha = (score <= -MATE_BOUND || aspirationWindow >= 400) ? -MATE_SCORE : score - aspirationWindow;
                }
                else {
                    //record the move if it's a mate in beta cutoff if it's not a mate, no matter how good it is don't
                    if (currChoice.move != null && score >= MATE_BOUND){
                        bestChoice = currChoice;
                    }
                    beta = (score >= MATE_BOUND || aspirationWindow >= 400) ? MATE_SCORE : score + aspirationWindow;
                }
                aspirationWindow *= 2;
            }

            Instant end = Instant.now();
            long timeElapsed = Duration.between(starts, end).toMillis();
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

            if (timeManager.shouldCancel()) {
                break;
            }

            depth++;
        }
        return bestChoice;
    }

    // Sorting by ID move > ttMove > promotions > MVV-LVA > Killer1 > Killer 2 > PST
    private List<Move> moveGenerator(Board board, boolean isCapture, int ply){
        if (isCapture){
            return boardHelper.sortMoves(board, board.pseudoLegalCaptures(), TT, ply,true);
        }
        return boardHelper.sortMoves(board,board.pseudoLegalMoves(), TT, ply,false);
    }

    /*
        Quiescence Search: At cutoff depth go through every non-quiet moves from the cutoff node until
                           there is no more captures, in terms of checks we will handle this under check extensions.
     */
    private int QSearch(Board board, int alpha, int beta, int ply) {
        TOTAL_NODES++;
        // new check without the need for 3 fold
        if (board.getHalfMoveCounter() >= 100 || board.isInsufficientMaterial()) {
            return 0;
        }

        // mate: in check with no legal move (only checked positions pay for this)
        /*boolean inCheck = board.isKingAttacked();
        if (inCheck && !boardHelper.hasLegalMove(board)) {
            return -MATE_SCORE + ply;
        }*/

        if (board.isKingAttacked()) {
            // no legal evasions -> loop never runs -> mate score is returned
            int bestValue = -MATE_SCORE + ply;
            for (Move move : moveGenerator(board, false, Math.min(ply, 99))) {
                if (!board.isMoveLegal(move, true)) continue;
                nnueEval.doMove(board, move);
                int score = -QSearch(board, -beta, -alpha, ply + 1);
                nnueEval.undoMove(board);

                if (score >= beta) {
                    TOTAL_PRUNES++;
                    return score;
                }
                if (score > bestValue) bestValue = score;
                if (score > alpha) alpha = score;
            }
            return bestValue;
        }

        int stand_pat = nnueEval.positionalEvaluation(board);
        int bestValue = stand_pat;

        // position's too good teh opponent won't play this so cutoff
        if (stand_pat >= beta) {
            TOTAL_PRUNES++;
            return stand_pat;
        }
        // A capture only matters if it beats alpha (update alpha based on standpat)
        if (alpha < stand_pat) {
            alpha = stand_pat;
        }

        for (Move move : moveGenerator(board, true, ply)) {
            if (!board.isMoveLegal(move, true)) continue;
            nnueEval.doMove(board, move);
            int score = -QSearch(board, -beta, -alpha, ply + 1);
            nnueEval.undoMove(board);

            if (score >= beta) {
                TOTAL_PRUNES++;
                return score;
            }

            if (score > bestValue){
                bestValue = score;
            }
            if (score > alpha) {
                alpha = score;
            }
        }
        return bestValue;
    }

    private MinimaxInfo Search(Board board, int alpha, int beta, int depth, int ply, SearchManager timeManager, int numExtension) {
        TOTAL_NODES++;
        // Empty PV for this node: must happen before any return so the parent never reads a stale line
        pvLength[ply] = ply;

        if (depth <= 0) {
            int score = QSearch(board, alpha, beta, ply);
            return new MinimaxInfo(score, null);
        }

        // Time management check
        if (timeManager.shouldCancel()) {
            return new MinimaxInfo(0, null);
        }

        // Draw detection, not at the root: it has to return a move even if the position occurred before
        if (ply > 0 && (board.isDraw())) {
            return new MinimaxInfo(0, null);
        }
        // Checkmate detection
        if (board.isMated()) {
            return new MinimaxInfo(-MATE_SCORE + ply, null);
        }

        // Transposition table lookup
        TranspositionTable.Entry entry = TT.getEntry(board.getZobristKey());
        // Add pv node condition, we should only return early if non-pv (less important nodes)
        if (entry != null && entry.depth >= depth && ply > 0
                && beta - alpha == 1) {
            int entryValue = scoreFromTT(entry.value, ply);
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

        //Pruning params
        boolean isKingAttacked = board.isKingAttacked();

        // Internal Iterative Reduction:
        // Just reduce depth if no move is found in TT, probably a bad branch
        if(depth >= IIR_DEPTH && !isKingAttacked && (entry == null || entry.move == null)){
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
        //Reverse Futility Pruning
        int futilityMargin = EngineParameters.RFP_MARGIN * depth;
        //If your score is so good you can take a big hit and still get the beta cutoff (exclusive), no need to search deeper
        //Only apply when we are at a relatively lower depths, at deeper depths there are more tactical nuances
        if (depth < RFP_DEPTH && staticEval - futilityMargin > beta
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
        boolean isFutile = !isKingAttacked && depth <= FP_DEPTH
                && Math.abs(alpha) < MATE_BOUND
                && staticEval + FP_BASE_MARGIN + FP_DEPTH_MARGIN * depth <= alpha && beta - alpha == 1;

        //Null move pruning
        // If you skip a turn and still manage to obtain a beta cutoff then we don't need to search further
        if (depth > NMP_DEPTH  && beta <= staticEval
                && !isKingAttacked && boardHelper.nullMovePruning(board)
        ){
            // stockfish style reduction
            //int R = 3 + depth / 4 + Math.min((staticEval - beta) / 200, 3);
            int R = NMP_BASE
                    + depth / NMP_DEPTH_DIVISOR
                    + Math.min((staticEval - beta) / NMP_EVAL_DIVISOR, NMP_EVAL_CAP);
            nnueEval.doNullMove(board);
            MinimaxInfo childInfo = Search(board, -beta, -(beta - 1), depth - 1 - R, ply + 1, timeManager, numExtension);
            int score = -childInfo.state_value;
            //Move move = childInfo.move;
            nnueEval.undoMove(board);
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
        for (Move move : moveGenerator(board, false, ply)) {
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

            /*
             Move extension:
             If our king is under attack extend the search by +1 depth but we shouldn't extend pass 16 ply because of time
             */
            int extension = numExtension < 16 && isKingAttacked ? 1 : 0;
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
                if (depth >= LMR_DEPTH && !isKingAttacked && isQuiet && !isPawnMove
                        && !givesCheck && beta - alpha == 1){
                    // Use ethereal's: 0.99 + ln(depth) * ln(moves) / 3.14
                    double base = LMR_BASE / 100.0;
                    double divisor = LMR_DIVISOR / 100.0;
                    reduction = (int) (base + Math.log(depth) * Math.log(moveCounter) / divisor);
                    /*if(!improving){
                        reduction++;
                    }
                     */
                    reduction = Math.clamp(reduction, 0, depth - 2);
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
                // add history heuristics here
                int side = board.getSideToMove().ordinal();
                int bonus = Math.min(depth * depth, 6000);
                if (isQuiet) {
                    /*
                    int side = board.getSideToMove().ordinal();
                    int bonus = Math.min(depth * depth, 6000);
                     */
                    boardHelper.updateHistory(side, move, bonus, false);

                    // malus for quiets that were tried and failed
                    for (int i = 0; i < quietCount; i++) {
                        boardHelper.updateHistory(side, quietsTried[i], -bonus, false);
                    }

                    /*
                    Storing killer moves based on ply, replacing killer moves by latest beta cutoff
                     */
                    if (!move.equals(boardHelper.killerMoves[0][ply])) {
                        boardHelper.killerMoves[1][ply] = boardHelper.killerMoves[0][ply];
                        boardHelper.killerMoves[0][ply] = move;
                    }

                }
                else if (isCapture) {
                    boardHelper.updateHistory(side, move, bonus, true);
                    for (int i = 0; i < captureCount; i++) {
                        boardHelper.updateHistory(side, capturesTried[i], -bonus, true);
                    }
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
        TT.store(board.getZobristKey(),  depth, scoreToTT(bestValue, ply), flag, bestMove);
        return new MinimaxInfo(bestValue, bestMove, depth);
    }

    // Mate scores count plies from the root of the search, but a stored position can be reached again at another ply
    // or in a later search, so the table holds them counted from the position itself
    private static int scoreToTT(int score, int ply){
        if (score >= MATE_BOUND){
            return score + ply;
        }
        if (score <= -MATE_BOUND){
            return score - ply;
        }
        return score;
    }

    private static int scoreFromTT(int score, int ply){
        if (score >= MATE_BOUND){
            return score - ply;
        }
        if (score <= -MATE_BOUND){
            return score + ply;
        }
        return score;
    }

    public static void main(String[] args){
        Board board = new Board();
        //board.loadFromFen("1k6/p5R1/r1p1R2p/B5pP/2P5/8/PP3PP1/2K5 w - - 0 34");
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