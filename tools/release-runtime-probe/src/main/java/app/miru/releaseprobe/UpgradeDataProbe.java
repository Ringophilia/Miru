// Copyright (c) 2026 Ringophilia and xiaomao
// SPDX-License-Identifier: MPL-2.0
package app.miru.releaseprobe;

import android.app.Activity;
import android.app.Application;
import android.app.Instrumentation;
import android.content.Context;
import android.database.DatabaseUtils;
import android.database.sqlite.SQLiteDatabase;
import android.os.Bundle;
import java.io.File;
import java.io.FileInputStream;
import java.security.MessageDigest;
import org.json.JSONObject;

/**
 * Optional, same-signer upgrade check. Run only while the app is stopped.
 * No activities, migrations, cookie access, record values or network requests.
 */
public final class UpgradeDataProbe extends Instrumentation {
    @Override public void onCreate(Bundle args) {
        super.onCreate(args);
        start();
    }

    @Override public void callApplicationOnCreate(Application application) {
        // Compare persisted state before normal startup can run recovery or background writes.
    }

    @Override public void onStart() {
        Bundle result = new Bundle();
        try {
            Context target = getTargetContext();
            if (!"app.miru.browser".equals(target.getPackageName())) throw new IllegalStateException();
            JSONObject state = new JSONObject();
            database(state, target, "library.db", "bookmarks", "bookmark_folders", "history");
            database(state, target, "miru-downloads.db", "downloads", "download_segments");
            database(state, target, "miru-playback.db", "playback_progress");
            File files = target.getFilesDir();
            state.put("session", fingerprint(new File(files, "chromium_session.json")));
            for (String key : new String[]{"miru_settings", "miru_player_settings", "miru_download_settings"}) {
                state.put(key, fingerprint(new File(files, "datastore/" + key + ".preferences_pb")));
            }
            result.putString("state", state.toString());
            finish(Activity.RESULT_OK, result);
        } catch (Exception error) {
            result.putString("error", error.getClass().getSimpleName());
            finish(Activity.RESULT_CANCELED, result);
        }
    }

    private static void database(JSONObject state, Context target, String name, String... tables) throws Exception {
        File file = target.getDatabasePath(name);
        if (!file.isFile()) {
            state.put(name, JSONObject.NULL);
            return;
        }
        JSONObject snapshot = new JSONObject();
        snapshot.put("file", fingerprint(file));
        snapshot.put("wal", fingerprint(new File(file.getPath() + "-wal")));
        // Never let Android's default corruption handler delete a database under test.
        try (SQLiteDatabase db = SQLiteDatabase.openDatabase(file.getPath(), null,
                SQLiteDatabase.OPEN_READONLY | SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                ignored -> { throw new IllegalStateException("Database unavailable"); })) {
            for (String table : tables) snapshot.put(table, DatabaseUtils.queryNumEntries(db, table));
        }
        state.put(name, snapshot);
    }

    private static Object fingerprint(File file) throws Exception {
        if (!file.isFile()) return JSONObject.NULL;
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        try (FileInputStream stream = new FileInputStream(file)) {
            byte[] bytes = new byte[65536];
            int count;
            while ((count = stream.read(bytes)) != -1) digest.update(bytes, 0, count);
        }
        return android.util.Base64.encodeToString(digest.digest(), android.util.Base64.NO_WRAP);
    }
}
