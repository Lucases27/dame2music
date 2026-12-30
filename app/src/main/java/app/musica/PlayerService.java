package app.musica;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.os.IBinder;

/** Mantiene viva la música con la pantalla apagada y muestra los controles en la notificación. */
public class PlayerService extends Service {
    private static PlayerService running;

    /** Se llama al empezar a sonar por un toque del usuario. */
    static void ensure(Context c) {
        if (running == null) c.startForegroundService(new Intent(c, PlayerService.class));
    }

    static void sync() {
        if (running != null) running.show();
    }

    @Override
    public IBinder onBind(Intent i) {
        return null;
    }

    @Override
    public void onCreate() {
        getSystemService(NotificationManager.class).createNotificationChannel(
                new NotificationChannel("player", "Reproductor", NotificationManager.IMPORTANCE_LOW));
    }

    @Override
    public int onStartCommand(Intent i, int flags, int id) {
        running = this;
        foreground();
        Player p = Player.get(this);
        String action = i == null ? null : i.getAction();
        if ("toggle".equals(action)) p.toggle();
        else if ("next".equals(action)) p.next();
        else if ("previous".equals(action)) p.previous();
        show();
        return START_NOT_STICKY;
    }

    @Override
    public void onDestroy() {
        if (running == this) running = null;
    }

    private void foreground() {
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(2, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
        } else {
            startForeground(2, notification());
        }
    }

    private void show() {
        Player p = Player.get(this);
        if (p.holding()) {
            foreground();
        } else {
            // En pausa la notificación queda, pero se puede descartar
            stopForeground(p.current == null ? STOP_FOREGROUND_REMOVE : STOP_FOREGROUND_DETACH);
            if (p.current != null) getSystemService(NotificationManager.class).notify(2, notification());
            running = null;
            stopSelf();
        }
    }

    private Notification notification() {
        Player p = Player.get(this);
        Library.Item it = p.current == null ? null : Library.get(p.current);
        return new Notification.Builder(this, "player").setSmallIcon(R.drawable.ic_note)
                .setContentTitle(it == null ? getString(R.string.app_name) : it.title)
                .setContentText(it == null ? "" : it.artist)
                .setOnlyAlertOnce(true).setVisibility(Notification.VISIBILITY_PUBLIC)
                .setContentIntent(PendingIntent.getActivity(this, 1,
                        new Intent(this, MainActivity.class).setAction("player"), PendingIntent.FLAG_IMMUTABLE))
                .addAction(action("previous", "Anterior", R.drawable.ic_previous))
                .addAction(action("toggle", p.active() ? "Pausar" : "Reproducir",
                        p.active() ? R.drawable.ic_pause : R.drawable.ic_play))
                .addAction(action("next", "Siguiente", R.drawable.ic_next))
                .setStyle(new Notification.MediaStyle().setMediaSession(p.session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2))
                .build();
    }

    private Notification.Action action(String name, String label, int icon) {
        return new Notification.Action.Builder(Icon.createWithResource(this, icon), label,
                PendingIntent.getForegroundService(this, 0, new Intent(this, PlayerService.class).setAction(name),
                        PendingIntent.FLAG_IMMUTABLE)).build();
    }
}
