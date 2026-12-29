package ChessEngine;

import com.github.bhlangonijr.chesslib.Board;
import com.github.bhlangonijr.chesslib.Constants;
import com.github.bhlangonijr.chesslib.Side;
import com.github.bhlangonijr.chesslib.move.Move;

import java.io.BufferedReader;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.Arrays;

public class uciLichess {
    public static void main(String[] args) throws Exception {
        //Declare new board
        Board board = new Board();
        //Declare my engine class
        Engine engine = new Engine();
        //Declare smol opening book
        SmallOpeningBook smallOpeningBook = new SmallOpeningBook();
        //Other readers
        BufferedReader reader = new BufferedReader(new InputStreamReader(System.in));
        Writer writer = new OutputStreamWriter(System.out);
        String input;

        while ((input = reader.readLine()) != null) {
            // Extract the prefix of the input to match the switch case
            String command = input.split(" ")[0]; // Extracts the command (e.g., "uci", "isready", etc.)
            switch (command) {
                case "uci":
                    writer.write("uciok\n");
                    writer.flush();
                    break;

                case "isready":
                    writer.write("readyok\n");
                    writer.flush();
                    break;

                case "ucinewgame":
                    engine.newGame();
                    break;

                case "position":
                    loadPosition(board, input);
                    writer.flush();
                    break;

                case "go":
                    if(smallOpeningBook.openingBook.containsKey(board.getZobristKey())){
                        System.out.println("Play opening move");
                        Move openingMove = smallOpeningBook.openingBook.get(board.getZobristKey());
                        writer.write("bestmove " + openingMove + "\n");
                    }
                    else {
                        SearchManager clock = SearchManager.fromUci(board.getSideToMove(), input);
                        Engine.MinimaxInfo engine_choice = engine.Think(board, clock);
                        if (engine_choice.move == null) {
                            writer.write("bestmove 0000\n");
                            writer.flush();
                            break;
                        }
                        //Getting move
                        Move bestMove = engine_choice.move;
                        int engine_state_value = engine_choice.state_value;
                        //Printing debug
                        System.out.println("Best move:" + bestMove + " State value:" + (float) engine_state_value / 100);
                        //Write to console
                        writer.write("bestmove " + bestMove + "\n");
                    }
                    writer.flush();
                    break;

                case "quit":
                    writer.close();
                    return;

                default:
                    writer.write("Unknown command\n");
                    writer.flush();
                    break;
            }
        }
    }
    // "position startpos moves e2e4 ..." or "position fen <fen> moves e2e4 ...". The moves are played on the board
    // rather than loading the final position as a FEN: the search only detects repetitions of positions in the
    // board's history, and loading a FEN empties it
    public static void loadPosition(Board board, String input){
        String[] tokens = input.trim().split("\\s+");
        int movesIndex = Arrays.asList(tokens).indexOf("moves");
        int fenEnd = movesIndex == -1 ? tokens.length : movesIndex;
        if (tokens.length > 2 && tokens[1].equals("fen")){
            board.loadFromFen(String.join(" ", Arrays.copyOfRange(tokens, 2, fenEnd)));
        }
        else {
            board.loadFromFen(Constants.startStandardFENPosition);
        }
        if (movesIndex != -1){
            for (int i = movesIndex + 1; i < tokens.length; i++){
                board.doMove(tokens[i]);
            }
        }
    }
}