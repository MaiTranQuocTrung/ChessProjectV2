package ChessEngine;

import com.github.bhlangonijr.chesslib.move.Move;
import java.util.Arrays;
import java.util.List;

public class TranspositionTable {
    private int size;
    private final Entry[] table;

    public TranspositionTable(int mbSize) {
        // Calculate number of entries based on memory size
        // Entry size â‰ˆ 32 bytes (long + 4 ints + Move object + flag)
        int numEntries = (mbSize * 1024 * 1024) / 32;
        // Round to power of 2 for efficient modulo
        int tableSize = Integer.highestOneBit(numEntries);
        table = new Entry[tableSize];
    }

    public static class Entry{
        long key;
        int depth;
        int value;
        FLAG flag;
        Move move;

        public Entry(long key, int depth, int value, FLAG flag, Move move){
            this.key = key;
            this.depth = depth;
            this.value = value;
            this.flag = flag;
            this.move = move;
        }
    }
    //clearing table
    public void clear(){
        Arrays.fill(table, null);
        size = 0;
    }

    public boolean containsKey(long key){
        int index = index(key);
        Entry entry = table[index];
        return entry != null && entry.key == key;
    }

    //generate index
    private int index(long key){
        return (int) (key & (table.length - 1));
    }

    // Get entry from table
    /*public Entry getEntry(long key){
        int index = index(key);
        if(containsKey(key)){
            return table[index];
        }
        return null;
    }
     */
    public Entry getEntry(long key) {
        Entry entry = table[index(key)];
        return entry != null && entry.key == key ? entry : null;
    }

    // Get the percentage filled
    public double getCapacity(){
        return 100.0 * size / table.length;
    }

    //storing data
    public void store(long key, int depth, int value, FLAG flag, Move move){
        int index = index(key);
        Entry oldEntry = table[index];

        if (oldEntry == null || replace(oldEntry,key,depth,flag)){
            if (oldEntry == null){
                size++;
            }
            table[index] = new Entry(key,depth,value,flag,move);
        }
    }

    private boolean replace(Entry currEntry, long newEntryKey, int newEntryDepth, FLAG newFlag){
        if (currEntry.key != newEntryKey){return true;}
        // A completed re-search can resolve a bound at the same depth.
        return currEntry.depth < newEntryDepth
                || (currEntry.depth == newEntryDepth && newFlag == FLAG.EXACT);
    }
}
