package neel.nex.player.modules.watchstats;

/** Where the recorder reads and writes day records. */
interface Days {
    /** Never null; empty when nothing is saved for the day. */
    DayLog get(int day);
    void put(int day, DayLog log);
    /** The user switched counting off. */
    boolean paused();
}
