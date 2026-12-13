package ChessEngine;

public class EngineParameters {
    // NMP
    public static int NMP_BASE = 3;
    public static int NMP_DEPTH_DIVISOR = 4;
    public static int NMP_EVAL_DIVISOR = 200;
    public static int NMP_EVAL_CAP = 3;
    public static int NMP_DEPTH = 2;

    // FP and RFP
    public static int RFP_MARGIN = 150;
    public static int FP_BASE_MARGIN = 100;
    public static int FP_DEPTH_MARGIN = 100;
    public static int RFP_DEPTH = 6;
    public static int FP_DEPTH = 3;
    // LMR
    public static double LMR_BASE = 75;
    public static double LMR_DIVISOR = 225;
    public static int LMR_DEPTH = 3;

    //aspW
    public static int ASPIRATION_WINDOW = 35;

    // IIR
    public static int IIR_DEPTH = 5;

}
