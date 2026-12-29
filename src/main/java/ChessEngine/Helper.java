package ChessEngine;

import com.github.bhlangonijr.chesslib.*;
import com.github.bhlangonijr.chesslib.move.Move;

import java.util.ArrayList;
import java.util.List;



public class Helper {
    static final int MATE_SCORE = 1000000;
    // Scores this close to MATE_SCORE are mates, the difference being the number of plies
    static final int MATE_BOUND = MATE_SCORE - 1000;
    private static final int FIFTY_MOVE_PLIES = 100;

    SimpleEval simpleEval = new SimpleEval();
    private Move idMove;
    public Move [][] killerMoves = new Move[2][100];
    // History heuristic
    public final int[][][] history = new int[2][64][64];
    //History heuristic for capture moves
    public final int[][][] captureHistory = new int[2][64][64];
    //fetching iterative deepening move
    public void iterativeDeepeningMove(Move move){
        this.idMove = move;
    }

    private int updateHistoryValue(int h, int bonus) {
        return h + bonus - h * Math.abs(bonus) / 6000;
    }

    public void updateHistory(int side, Move m, int bonus, boolean isCapture) {

        int from = m.getFrom().ordinal();
        int to = m.getTo().ordinal();

        if (isCapture) {
            int h = captureHistory[side][from][to];
            captureHistory[side][from][to] = updateHistoryValue(h, bonus);
        } else {
            int h = history[side][from][to];
            history[side][from][to] = updateHistoryValue(h, bonus);
        }
    }

    // Record killers, history heuristic and decay
    void recordCutoff(Board board, Move move, int depth, int ply, boolean capture, Move[] tried, int count) {
        int side = board.getSideToMove().ordinal();
        int bonus = Math.min(depth * depth, 6000);
        updateHistory(side, move, bonus, capture);
        for (int i = 0; i < count; i++) {
            updateHistory(side, tried[i], -bonus, capture);
        }
        if (!capture && !move.equals(killerMoves[0][ply])) {
            killerMoves[1][ply] = killerMoves[0][ply];
            killerMoves[0][ply] = move;
        }
    }

    // Keep the existing LMR eligibility rules. A quiet move that recently
    // caused cutoffs deserves a closer look, even when ordered after captures.
    int lateMoveReduction(Side side, Move move, int ply, int depth, int moveNumber) {
        int h = history[side.ordinal()][move.getFrom().ordinal()][move.getTo().ordinal()];
        double reduction = 0.75 + Math.log(depth) * Math.log(moveNumber) / 2.25;
        if (move.equals(killerMoves[0][ply]) || move.equals(killerMoves[1][ply])) {
            reduction -= 1.0;
        }
        return Math.clamp((int) (reduction - h / 4000.0), 0, depth - 2);
    }

    //Null move pruning
    public boolean nullMovePruning(Board board){
        if (!board.getBackup().isEmpty() && board.getBackup().getLast().getMove() == Constants.emptyMove) {
            return false;
        }
        // King's bitboard
        long kingBitboard = board.getBitboard(Piece.make(board.getSideToMove(), PieceType.KING));
        // Pawn's bitboard
        long pawnBitboard = board.getBitboard(Piece.make(board.getSideToMove(), PieceType.PAWN));
        // All pieces bitboard
        long allPiecesBitboard = board.getBitboard(board.getSideToMove());
        // As long as we have other pieces on the board that are not king and pawns, allow null move pruning
        return (kingBitboard | pawnBitboard) != allPiecesBitboard;
    }

    public boolean isCapture(Board board, Move move){
        Square origin = move.getFrom();
        // What is the square the piece is moving to
        Square destination = move.getTo();
        // get piece at destination square
        Piece destinationPiece = board.getPiece(destination);
        // get piece at origin
        Piece originPiece = board.getPiece(origin);
        // Normal capture: an enemy piece on the destination square
        if (originPiece != Piece.NONE && destinationPiece != Piece.NONE && destinationPiece.getPieceSide() != originPiece.getPieceSide()){
            return true;
        }
        // En passant: a pawn changes file onto an empty square
        return originPiece != Piece.NONE && originPiece.getPieceType() == PieceType.PAWN
                && destinationPiece == Piece.NONE && origin.getFile() != destination.getFile();
    }

    List<Move> generateMoves(Board board, TranspositionTable tt, int ply, boolean tactical) {
        if (!tactical) {
            // Quiescence can search evasions past the last killer slot.
            int orderingPly = Math.min(ply, killerMoves[0].length - 1);
            return sortMoves(board, board.pseudoLegalMoves(), tt, orderingPly, false);
        }
        // chesslib's capture generator excludes non-capturing promotions.
        boolean white = board.getSideToMove() == Side.WHITE;
        long pawns = board.getBitboard(white ? Piece.WHITE_PAWN : Piece.BLACK_PAWN);
        long promotionRank = Bitboard.getRankbb(white ? Rank.RANK_7 : Rank.RANK_2);
        List<Move> moves;
        if ((pawns & promotionRank) != 0) {
            moves = board.pseudoLegalMoves();
            moves.removeIf(m -> m.getPromotion() == Piece.NONE && !isCapture(board, m));
        } else {
            moves = board.pseudoLegalCaptures();
        }
        return sortMoves(board, moves, tt, ply, true);
    }

    // Called outside check. One legal pawn push or king step disproves stalemate
    // without generating and testing every move at each quiescence node.
    static boolean hasLegalMove(Board board) {
        Side side = board.getSideToMove();
        boolean white = side == Side.WHITE;
        long pawns = board.getBitboard(white ? Piece.WHITE_PAWN : Piece.BLACK_PAWN);
        long pushes = (white ? pawns << 8 : pawns >>> 8) & ~board.getBitboard();
        if (pushes != 0) {
            int to = Long.numberOfTrailingZeros(pushes);
            Square from = Square.squareAt(to + (white ? -8 : 8));
            // Only king safety matters here, including a push onto the last rank.
            if (board.isMoveLegal(new Move(from, Square.squareAt(to)), false)) return true;
        }
        Square king = board.getKingSquare(side);
        long targets = Bitboard.getKingAttacks(king, ~board.getBitboard(side));
        while (targets != 0) {
            Square to = Square.squareAt(Long.numberOfTrailingZeros(targets));
            if (board.isMoveLegal(new Move(king, to), false)) return true;
            targets &= targets - 1;
        }
        for (Move move : board.pseudoLegalMoves()) {
            if (board.isMoveLegal(move, false)) return true;
        }
        return false;
    }

    static boolean isRuleDraw(Board board) {
        return board.getHalfMoveCounter() >= FIFTY_MOVE_PLIES || board.isInsufficientMaterial() || board.isRepetition();
    }

    static boolean isClockSensitive(Board board, int depth, int remainingExtensions) {
        return board.getHalfMoveCounter() + depth + remainingExtensions >= FIFTY_MOVE_PLIES;
    }

    public List<Move> sortMoves(Board board, List<Move> moves, TranspositionTable tt, int ply, boolean qSearch){
        // legality check moved to search for efficiency (pruning doesn't search all of the moves in sortMoves)
        List<MoveInfo> moveScores = new ArrayList<>(moves.size());
        for (Move move : moves){
            int value = qSearch ? calculateCaptureMoveValue(board, move, tt)
                    : calculateMoveValue(board, move, tt, ply);
            moveScores.add(new MoveInfo(move, value));
        }
        moveScores.sort((a, b) -> b.value - a.value);
        List<Move> sorted = new ArrayList<>(moveScores.size());
        for (MoveInfo mi : moveScores) sorted.add(mi.move);
        return sorted;
    }

    // Calculating the value of each moves according to MVV-LVA but checking TT moves first + valuing promotions and checks
    //Ordering scheme as such ID Move > TT move > MVV-LVA > Promotion > Killer 1 > Killer 2 > PST
    private int calculateMoveValue(Board board, Move move, TranspositionTable transpositionTable, int ply){
        //ID value should always be looked at first but only at root node
        if (ply == 0 && move.equals(idMove)) {
            return 60000;
        }
        //Transposition value
        TranspositionTable.Entry node = transpositionTable.getEntry(board.getZobristKey());
        if (node != null && move.equals(node.move)){
                return 50000 + node.depth;
        }
        // Promotion Handling
        if (move.getPromotion() == Piece.WHITE_QUEEN || move.getPromotion() == Piece.BLACK_QUEEN) {
            return 35000;
        }
        // move info
        int side = board.getSideToMove().ordinal();
        int from = move.getFrom().ordinal();
        int to = move.getTo().ordinal();
        //Capture move ordering
        if(isCapture(board,move)){
            return 30000 + MVV_LVA(board,move) + captureHistory[side]
                    [from][to];
        }
        //Quiet move ordering
        else {
            int quietScore;
            //Killer moves
            if (killerMoves[0][ply] != null && move.equals(killerMoves[0][ply])) {
                return 9000;
            }

            if (killerMoves[1][ply] != null && move.equals(killerMoves[1][ply])) {
                return 7000;
            }
            quietScore = PST(board, move) + history[side]
                    [from][to];
            return quietScore;
        }
    }

    //Move ordering move Q-search
    private int calculateCaptureMoveValue(Board board, Move move,TranspositionTable transpositionTable){
        // move info
        int side = board.getSideToMove().ordinal();
        int from = move.getFrom().ordinal();
        int to = move.getTo().ordinal();
        // TT values are good
        int score = 0;
        if (transpositionTable.containsKey(board.getZobristKey())){
            TranspositionTable.Entry node = transpositionTable.getEntry(board.getZobristKey());
            Move TT_move = node.move;
            if(move.equals(TT_move)){
                score +=  4000 - node.depth;
            }
        }

        if (move.getPromotion() == Piece.WHITE_QUEEN || move.getPromotion() == Piece.BLACK_QUEEN) {
            score += 2000; // Promotions are highly prioritized
        }
        score += 3000 + MVV_LVA(board, move) + captureHistory[side][from][to];
        return score;
    }

    private int MVV_LVA(Board board, Move move){
        // Origin square and destination square
        Square origin = move.getFrom();
        Square destination = move.getTo();
        // Getting the pieces at origin and destination
        Piece originPiece = board.getPiece(origin);
        Piece destinationPiece = board.getPiece(destination);
        // Getting the piece type of victim and attacker
        PieceType origin_piece_type = originPiece.getPieceType();
        PieceType destination_piece_type = destinationPiece == Piece.NONE ? PieceType.PAWN : destinationPiece.getPieceType();
        // Getting the values of attacker and victim
        int origin_piece_value = simpleEval.pieceWorthMg(origin_piece_type);
        int destination_piece_value = simpleEval.pieceWorthMg(destination_piece_type);
        return destination_piece_value * 10 - origin_piece_value;
    }

    private int PST(Board board, Move move){
        // Information about the move
        Square destination = move.getTo();
        Square origin = move.getFrom();

        // get the piece type of the move
        PieceType pieceType = board.getPiece(origin).getPieceType();
        Side pieceSide =  board.getPiece(origin).getPieceSide();

        // Get the single piece's bitboard for origin and then the move
        long pieceBitboardOrigin = origin.getBitboard();
        long pieceBitboardDestination = destination.getBitboard();

        //Loop through the bitboard (this is actually the same as the for loop bitwise shift method but super fast)
        int originIndex = Long.numberOfTrailingZeros(pieceBitboardOrigin);
        int destinationIndex = Long.numberOfTrailingZeros(pieceBitboardDestination);

        // Value we will be returning
        int value;
        if (pieceSide == Side.BLACK) {
            value = switch (pieceType) {
                case PAWN -> simpleEval.pawn_table_md[destinationIndex] - simpleEval.pawn_table_md[originIndex];
                case BISHOP -> simpleEval.bishop_table_md[destinationIndex] - simpleEval.bishop_table_md[originIndex];
                case KNIGHT -> simpleEval.knight_table_md[destinationIndex] - simpleEval.knight_table_md[originIndex];
                case QUEEN -> simpleEval.queen_table_md[destinationIndex] - simpleEval.queen_table_md[originIndex];
                case ROOK -> simpleEval.rook_table_md[destinationIndex] - simpleEval.rook_table_md[originIndex];
                case KING -> simpleEval.king_table_md[destinationIndex] - simpleEval.king_table_md[originIndex];
                case null, default -> 0;
            };
        }
        else{
            value = switch (pieceType) {
                case PAWN -> simpleEval.pawn_table_md[simpleEval.flip(destinationIndex)] - simpleEval.pawn_table_md[simpleEval.flip(originIndex)];
                case BISHOP -> simpleEval.bishop_table_md[simpleEval.flip(destinationIndex)] - simpleEval.bishop_table_md[simpleEval.flip(originIndex)];
                case KNIGHT -> simpleEval.knight_table_md[simpleEval.flip(destinationIndex)] - simpleEval.knight_table_md[simpleEval.flip(originIndex)];
                case QUEEN -> simpleEval.queen_table_md[simpleEval.flip(destinationIndex)] - simpleEval.queen_table_md[simpleEval.flip(originIndex)];
                case ROOK -> simpleEval.rook_table_md[simpleEval.flip(destinationIndex)] - simpleEval.rook_table_md[simpleEval.flip(originIndex)];
                case KING -> simpleEval.king_table_md[simpleEval.flip(destinationIndex)] - simpleEval.king_table_md[simpleEval.flip(originIndex)];
                case null, default -> 0;
            };
        }
        return value;
    }

    // Mate scores count plies from the root of the search, but a stored position can be reached again at another ply
    // or in a later search, so the table holds them counted from the position itself
    static int scoreToTT(int score, int ply){
        if (score >= MATE_BOUND){
            return score + ply;
        }
        if (score <= -MATE_BOUND){
            return score - ply;
        }
        return score;
    }

    static int scoreFromTT(int score, int ply){
        if (score >= MATE_BOUND){
            return score - ply;
        }
        if (score <= -MATE_BOUND){
            return score + ply;
        }
        return score;
    }

    //clear history
    public void clearHistory() {
        for (int s = 0; s < 2; s++) {
            for (int f = 0; f < 64; f++) {
                java.util.Arrays.fill(history[s][f], 0);
                java.util.Arrays.fill(captureHistory[s][f], 0);
            }
        }
    }

    // clear killers
    public void clearKillers() {
        for (int i = 0; i < 2; i++)
            java.util.Arrays.fill(killerMoves[i], null);
    }


    private static class MoveInfo{
        Move move;
        int value;

        public MoveInfo(Move move, int value){
            this.move = move;
            this.value = value;
        }
    }
}