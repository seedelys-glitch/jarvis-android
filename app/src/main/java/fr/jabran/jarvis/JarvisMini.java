package fr.jabran.jarvis;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.Context;
import android.content.Intent;
import android.widget.RemoteViews;

/**
 * Petit widget à 3 boutons (23/12/2026, demande de Jabran : « un widget où je peux parler directement, envoyer une
 * photo et changer de mode, qui rentre dans cet espace ») : 2 cases de large par défaut, on peut l'étirer.
 * Parler = comme « Eh Jarvis » ; Photo = l'appareil photo ou la galerie, puis Jarvis analyse ; Modes = les modes du PC ; Équipe = la page L'équipe.
 */
public class JarvisMini extends AppWidgetProvider {
    static final String EXTRA_WIDGET = "widget";

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        for (int id : ids) m.updateAppWidget(id, vue(c));
    }

    static RemoteViews vue(Context c) {
        RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget_mini);
        v.setOnClickPendingIntent(R.id.mini_parler, PendingIntent.getActivity(c, 50,
                new Intent(c, ParlerJarvis.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_NO_ANIMATION),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        v.setOnClickPendingIntent(R.id.mini_photo, ouvrir(c, 51, "photo"));
        v.setOnClickPendingIntent(R.id.mini_modes, ouvrir(c, 52, "modes"));
        v.setOnClickPendingIntent(R.id.mini_equipe, ouvrir(c, 53, "equipe"));
        return v;
    }

    private static PendingIntent ouvrir(Context c, int code, String quoi) {
        Intent i = new Intent(c, MainActivity.class).putExtra(EXTRA_WIDGET, quoi)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return PendingIntent.getActivity(c, code, i, PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
