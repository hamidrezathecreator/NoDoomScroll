package org.nodoomscroll;

import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.database.sqlite.SQLiteDatabase;
import android.database.sqlite.SQLiteOpenHelper;

/** SQLite storage. Use only from the :enforcement process. */
public class Store extends SQLiteOpenHelper {
    public Store(Context context) { super(context, "nds.db", null, 1); }

    @Override
    public void onCreate(SQLiteDatabase db) {
        db.execSQL("CREATE TABLE state (id INTEGER PRIMARY KEY, data BLOB NOT NULL)");
        db.execSQL("CREATE TABLE apps (name TEXT PRIMARY KEY)"); // fallback if state is damaged
        db.execSQL("CREATE TABLE stats (day TEXT, app TEXT, metric TEXT, value INTEGER NOT NULL,"
                + " PRIMARY KEY (day, app, metric))");
    }

    @Override
    public void onUpgrade(SQLiteDatabase db, int from, int to) { }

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

    /** Keeps 90 days including today. */
    public void prune(String today) {
        getWritableDatabase().execSQL("DELETE FROM stats WHERE day < date(?, '-89 days')", new Object[] {today});
    }
}
