package io.opennoodoe.app;

import android.app.DownloadManager;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * The system says a download ended (also with the app closed): MapStore checks the file and puts it in place. Only the downloads
 * MapStore started count; anything else (another id, a fake broadcast) is ignored, and every file is checked by its sha256 anyway.
 */
public final class MapDownloadReceiver extends BroadcastReceiver {
    @Override public void onReceive(Context context, Intent intent) {
        if (!DownloadManager.ACTION_DOWNLOAD_COMPLETE.equals(intent.getAction())) return;
        long id = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1);
        if (id < 0) return;
        final PendingResult pending = goAsync();
        MapStore.get(context).onComplete(id, pending::finish);
    }
}
