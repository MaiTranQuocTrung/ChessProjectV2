[![Lichess Bullet](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Flichess.org%2Fapi%2Fuser%2FKingBobIV&query=%24.perfs.bullet.rating&label=Bullet&logo=lichess)](https://lichess.org/@/KingBobIV)
[![Lichess Blitz](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Flichess.org%2Fapi%2Fuser%2FKingBobIV&query=%24.perfs.blitz.rating&label=Blitz&logo=lichess)](https://lichess.org/@/KingBobIV)
[![Lichess Rapid](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Flichess.org%2Fapi%2Fuser%2FKingBobIV&query=%24.perfs.rapid.rating&label=Rapid&logo=lichess)](https://lichess.org/@/KingBobIV)
[![Lichess Classical](https://img.shields.io/badge/dynamic/json?url=https%3A%2F%2Flichess.org%2Fapi%2Fuser%2FKingBobIV&query=%24.perfs.classical.rating&label=Classical&logo=lichess)](https://lichess.org/@/KingBobIV)
# ChessEngine (King Bob IV)

A personal deep dive into chess programming. This is my second attempt at writing a chess engine. My first attempt was using a traditional minimax implementation which turned out to be super complicated down the line.
I have decided to recompile the program to a negamax framework and rework all of the evaluation along with the engine.


## Features

### Search
- Alpha-beta pruning
- Transposition table (reuse values from ID and move ordering)
- Quiescence search
- Iterative deepening
- Null move pruning 
- Reverse futility pruning (150 × depth margin)
- Futility Pruning
- Aspiration window (+/- 35 window size)
- Check extension
- Principal Variation Search
- Late Move Reduction

### Move Ordering
- MVV-LVA sorted moves
- Iterative deepening first move
- TT moves
- History Heuristics
- 2 Killer moves
- PST

### Evaluation
- **NNUE**: a (768 -> 1024)x2 -> 1 neural network trained from scratch on 97 million Lichess positions evaluated by
  Stockfish (`NNUEEval`, network file in `src/main/resources`). How it works and how it was trained:
  [NNUE: architecture and training](#nnue-architecture-and-training)
- **Efficient updates**: each position's accumulators are computed from the previous ply's, changing 2 input
  neurons for a quiet move, 3 for a capture and 4 for castling

The previous hand-crafted evaluation (`SimpleEval`: tapered material, piece-square tables, passed pawns, mobility)
is still `OldEngine`'s evaluation, and move ordering uses its piece values and tables.

## NNUE: architecture and training

The network was designed and trained from scratch for this engine. Stockfish only supplied the training labels, its
evaluations of the positions; no Stockfish network or weights are used. The training code is a separate Python
project, ChessNNUE, which is not part of this repository: this repository holds the inference code (`NNUEEval.java`,
`Network.java`) and the trained network.

### Network architecture

```text
side to move's view -> 768 inputs -> 1024 accumulator --+
                                                        +--> 2048 -> SCReLU -> 1 output -> x 400 = centipawns
other side's view   -> 768 inputs -> 1024 accumulator --+
                       (both views use the same weights)
```

- **Inputs**: 768 binary neurons, one per (colour, piece type, square), 2 x 6 x 64. A neuron is 1 when that piece
  stands on that square, so at most 32 are on.
- **Two perspectives**: the position is encoded twice, as White sees it (the board as is) and as Black sees it (the
  board flipped vertically so a1 becomes a8, with the colours swapped). Both use the same weights, so the network
  learns one notion of "my pieces" and "the opponent's pieces" that serves either side.
- **Accumulator** (hidden layer): 1024 neurons per perspective, the sum of a bias and the weight rows of the active
  inputs.
- **Output**: the side to move's accumulator followed by the other side's, 2048 values, goes through SCReLU
  (`clamp(x, 0, 1)^2`) into a single output neuron. Its value times 400 is the evaluation in centipawns from the side
  to move's point of view. Since the side to move's half always comes first, the network knows whose turn it is.
- **Size**: 789,505 parameters: 768 x 1024 accumulator weights, 1024 accumulator biases, 2048 output weights and one
  output bias.
- **Quantization**: the network is trained with floating point numbers and stored as integers, so the engine
  evaluates with integer arithmetic only. Accumulator weights and biases are multiplied by 255 and stored as int16,
  output weights by 64 (int16) and the output bias by 255 x 64 (int32). This moves evaluations by 6 cp on average.
- **File format** of `src/main/resources/nnue-768x1024.nnue` (1.58 MB, little-endian): seven int32 (`"NNUE"`,
  version 1, 768 inputs, hidden size 1024, 255, 64, output scale 400), then the int16 accumulator weights
  `[768][1024]`, the int16 accumulator biases `[1024]`, the int16 output weights `[2048]` (side-to-move half first)
  and the int32 output bias. Weight row `colour * 384 + piece type * 64 + square` belongs to that input neuron, with
  a1 = 0 and pawn = 0 ... king = 5.

## Challenge it on Lichess

The engine is hosted as the Lichess bot **[KingBobIV](https://lichess.org/@/KingBobIV)**. It accepts **Blitz**, **Rapid**, and **Classical** games.

1. Sign in at [lichess.org](https://lichess.org).
2. Open the bot profile: [https://lichess.org/@/KingBobIV](https://lichess.org/@/KingBobIV).
3. Click **Challenge** (the crossed swords).
4. Pick a Blitz, Rapid, or Classical time control, then send the challenge.
5. Wait for the bot to accept. It only accepts while it is online — check the profile for a green **Active** status.

You can also challenge from any Lichess game screen: click **Play with a friend**, paste `KingBobIV` as the opponent, and send the invite.

