package org.nodoomscroll;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/** SQLite storage. Use only from the :enforcement process. */
public class Store extends SQLiteOpenHelper {
    public Store(Context context) { super(context, "nds.db", null, 2); }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE state (id INTEGER PRIMARY KEY, data BLOB NOT NULL)");
        db.execSQL("CREATE TABLE apps (name TEXT PRIMARY KEY)"); // fallback if state is damaged
        db.execSQL("CREATE TABLE stats (day TEXT, app TEXT, metric TEXT, value INTEGER NOT NULL,"
                + " PRIMARY KEY (day, app, metric))");
        opens(db);
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int from, int to) {
        if (from < 2) opens(db);
    }

    private static void opens(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE IF NOT EXISTS opens (ts INTEGER NOT NULL, app TEXT NOT NULL)");
        db.execSQL("CREATE INDEX IF NOT EXISTS opens_ts ON opens (ts)");
    }

    public void save(byte[] state, Iterable<String> protectedApps) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            ContentValues v = new ContentValues();
            v.put("id", 1);
            v.put("data", state);
            db.replaceOrThrow("state", null, v);
            db.delete("apps", null, null);
            for (String name : protectedApps) db.execSQL("INSERT INTO apps VALUES (?)", new Object[] {name});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** null on first run. */
    public byte[] load() {
        try (Cursor c = getReadableDatabase().rawQuery("SELECT data FROM state WHERE id = 1", null)) {
            return c.moveToFirst() ? c.getBlob(0) : null;
        }
    }

    public java.util.Set<String> lastApps() {
        java.util.Set<String> out = new java.util.HashSet<>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT name FROM apps", null)) {
            while (c.moveToNext()) out.add(c.getString(0));
        }
        return out;
    }

    /** metric: opens, millis, blocked, leave, requests, cancelled, sessions. day is ISO yyyy-mm-dd. */
    public void count(String day, String app, String metric, long add) {
        SQLiteDatabase db = getWritableDatabase();
        db.beginTransaction();
        try {
            Object[] key = {day, app, metric};
            db.execSQL("INSERT OR IGNORE INTO stats VALUES (?, ?, ?, 0)", key);
            db.execSQL("UPDATE stats SET value = value + ? WHERE day = ? AND app = ? AND metric = ?",
                    new Object[] {add, day, app, metric});
            db.setTransactionSuccessful();
        } finally {
            db.endTransaction();
        }
    }

    /** "day,app,metric,value" for display. */
    public java.util.ArrayList<String> rows() {
        var out = new java.util.ArrayList<String>();
        try (Cursor c = getReadableDatabase().rawQuery("SELECT * FROM stats ORDER BY day", null)) {
            while (c.moveToNext())
                out.add(c.getString(0) + "," + c.getString(1) + "," + c.getString(2) + "," + c.getLong(3));
        }
        return out;
    }

    public int value(String day, String app, String metric) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT value FROM stats WHERE day = ? AND app = ? AND metric = ?",
                new String[] {day, app, metric})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** Sum of one metric across all apps on a day. */
    public int sum(String day, String metric) {
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT COALESCE(SUM(value), 0) FROM stats WHERE day = ? AND metric = ?",
                new String[] {day, metric})) {
            return c.moveToFirst() ? c.getInt(0) : 0;
        }
    }

    /** Records the time an app was opened (protected or substitute). */
    public void open(long ts, String app) {
        getWritableDatabase().execSQL("INSERT INTO opens VALUES (?, ?)", new Object[] {ts, app});
    }

    public void pruneOpens(long before) {
        getWritableDatabase().execSQL("DELETE FROM opens WHERE ts < ?", new Object[] {before});
    }

    /** Open timestamps for one app at or after `since`, oldest first. */
    public long[] opensSince(String app, long since) {
        var out = new java.util.ArrayList<Long>();
        try (Cursor c = getReadableDatabase().rawQuery(
                "SELECT ts FROM opens WHERE app = ? AND ts >= " + since + " ORDER BY ts", new String[] {app})) {
            while (c.moveToNext()) out.add(c.getLong(0));
        }
        long[] result = new long[out.size()];
        for (int i = 0; i < result.length; i++) result[i] = out.get(i);
        return result;
    }

    /** Keeps 90 days including today. */
    public void prune(String today) {
        getWritableDatabase().execSQL("DELETE FROM stats WHERE day < date(?, '-89 days')", new Object[] {today});
    }
}
